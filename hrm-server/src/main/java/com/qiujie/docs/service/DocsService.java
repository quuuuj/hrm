package com.qiujie.docs.service;

import cn.hutool.core.io.FileUtil;
import com.alibaba.excel.exception.ExcelDataConvertException;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
import com.qiujie.common.enums.BusinessStatusEnum;
import com.qiujie.common.storage.MinioStorageService;
import com.qiujie.docs.dto.DocsExportRow;
import com.qiujie.docs.dto.DocsImportResult;
import com.qiujie.docs.dto.DocsImportRow;
import com.qiujie.security.ServiceException;
import com.qiujie.util.EasyExcelUtil;
import com.qiujie.util.ObjectDownloadWriter;
import com.qiujie.docs.entity.Docs;
import com.qiujie.docs.mapper.DocsMapper;
import com.qiujie.docs.vo.StaffDocsVO;
import com.qiujie.staff.entity.Staff;
import com.qiujie.staff.mapper.StaffMapper;
import com.alibaba.fastjson.JSON;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 文件中心服务（普通附件）。
 *
 * @Author qiujie
 * @Date 2022/2/24
 * @Version 1.0
 */
@Service
public class DocsService extends ServiceImpl<DocsMapper, Docs> {

    private static final Logger log = LoggerFactory.getLogger(DocsService.class);

    @Autowired
    private MinioStorageService storageService;

    @Autowired
    private DocsMapper docsMapper;

    @Autowired
    private StaffMapper staffMapper;

    /**
     * 由独立任务按各自保留期清理的对象前缀，孤儿清理不得越界删除。
     * task-source / task-result / task-error 由 FileTaskCleanupJob 按 file-task.retention-days 处理，
     * 早于该保留期删除会让用户在任务有效期内无法下载；kb/ 由文档模块自行清理。
     */
    private static final List<String> MANAGED_ELSEWHERE_PREFIXES = List.of(
            "task-source/", "task-result/", "task-error/", "kb/");

    /** 导入结果最多返回的跳过明细条数，避免整表出错时响应体过长 */
    private static final int MAX_ERROR_DETAILS = 20;

    /** 导入预取（存储路径、上传者）时的 IN 批大小 */
    private static final int QUERY_BATCH_SIZE = 500;

    /**
     * 附件下载：只允许下载登记在 sys_docs 中的对象。
     * <p>
     * 文件中心与其他模块共用同一个 MinIO 桶，不校验归属时，
     * 持有 {@code system:docs:download} 的账号可以用对象键直接读取
     * {@code kb/}（知识库源文件）与 {@code task-source/}（他人导入的原始 Excel）。</p>
     */
    public void download(String filename, HttpServletResponse response) throws IOException {
        if (!isRegisteredAttachment(filename)) {
            writeNotFound(response);
            return;
        }
        ObjectDownloadWriter.write(storageService, filename, response);
    }

    /**
     * 头像下载：对象键需被 {@code sys_staff.avatar} 引用。
     * 头像只写对象、不建 sys_docs 行，用附件的登记规则会全部拒绝。
     */
    public void downloadAvatar(String filename, HttpServletResponse response) throws IOException {
        Long refs = staffMapper.selectCount(new QueryWrapper<Staff>().eq("avatar", filename));
        if (refs == null || refs == 0) {
            writeNotFound(response);
            return;
        }
        ObjectDownloadWriter.write(storageService, filename, response);
    }

    private boolean isRegisteredAttachment(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        return count(new QueryWrapper<Docs>().eq("name", key)) > 0;
    }

    /** 与 ObjectDownloadWriter 的缺失响应保持一致：直接写响应体，不走 sendError */
    private void writeNotFound(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_NOT_FOUND);
        response.setContentType("application/json;charset=utf-8");
        response.getWriter().write(JSON.toJSONString(Response.error(BusinessStatusEnum.FILE_NOT_EXIST)));
    }

    public ResponseDTO add(Docs docs) {
        if (save(docs)) {
            return Response.success();
        }
        return Response.error();
    }

    /**
     * 物理删除：行与物理文件一起消失。
     * <p>
     * 物理文件在事务提交后删除（{@code name} 有唯一约束，不存在被其他行共享的可能）。
     * 行已不存在（重复删除、并发删除）一律返回成功；不存在的 id 与已删 id 在物理删除后
     * 无法区分，按调用方参数错误处理没有价值。
     * </p>
     */
    public ResponseDTO delete(Integer id) {
        Docs doc = docsMapper.selectById(id);
        if (doc == null) {
            return Response.success();
        }
        // 并发删除：行已被别的请求删掉，removeById 影响行数为 0，此时对对象再删一次是幂等的
        removeById(id);
        deleteObjectAfterCommit(doc.getName());
        return Response.success();
    }

    /**
     * 物理文件删除保持在事务提交后执行：提交前删对象，一旦回滚就留下「行在、文件没了」的坏行。
     */
    private void deleteObjectAfterCommit(String storageKey) {
        if (storageKey == null) {
            return;
        }
        Runnable task = () -> {
            try {
                storageService.delete(storageKey);
            } catch (Exception e) {
                log.warn("删除物理文件失败（对象将由孤儿清理兜底）: {}", storageKey, e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public ResponseDTO deleteBatch(List<Integer> ids) {
        for (Integer id : ids) {
            delete(id);
        }
        return Response.success();
    }

    public ResponseDTO edit(Docs docs) {
        if (updateById(docs)) {
            return Response.success();
        }
        return Response.error();
    }

    public ResponseDTO query(Integer id) {
        Docs docs = getById(id);
        if (docs != null) {
            return Response.success(docs);
        }
        return Response.error();
    }

    public ResponseDTO list(Integer current, Integer size, String oldName, String staffName) {
        if (oldName == null) {
            oldName = "";
        }
        if (staffName == null) {
            staffName = "";
        }
        IPage<StaffDocsVO> config = new Page<>(current, size);
        IPage<StaffDocsVO> page = this.docsMapper.listStaffDocsVO(config, oldName, staffName);
        Map map = new HashMap();
        map.put("pages", page.getPages());
        map.put("total", page.getTotal());
        map.put("list", page.getRecords());
        return Response.success(map);
    }

    public void export(HttpServletResponse response, String filename) throws IOException {
        List<DocsExportRow> rows = this.docsMapper.listForExport();
        EasyExcelUtil.write(response, rows, filename, DocsExportRow.class);
    }

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(
            "jpg", "jpeg", "png", "gif", "bmp", "webp");

    /**
     * 头像上传（小文件直传 MinIO），复用文件名前缀兼容旧逻辑
     */
    public ResponseDTO upload(MultipartFile file, Integer staffId) throws IOException {
        if (file.isEmpty()) {
            return Response.error(BusinessStatusEnum.FILE_NOT_EXIST);
        }
        String originalFilename = file.getOriginalFilename();
        String extName = FileUtil.extName(originalFilename);
        if (!ALLOWED_EXTENSIONS.contains(extName.toLowerCase())) {
            return Response.error("不支持的文件类型: " + extName);
        }
        String filename = cn.hutool.core.util.IdUtil.fastSimpleUUID().substring(2, 22) + "." + extName;
        storageService.put(filename, file.getBytes());
        Map<String, Object> result = new HashMap<>();
        result.put("name", filename);
        return Response.success(result);
    }

    /**
     * Excel 导入：合法的行照常入库，不合法的行跳过并在结果里回报原因。
     * <p>
     * 表头缺列拒绝整个文件——缺列时每一行都会解析成空对象，逐行跳过只会让用户看到
     * 「成功 0 条」而不知道问题出在表头。表头齐备后按行校验，单行写入失败不影响其他行，
     * 因此本方法<b>不加事务</b>：整批事务会把先前成功写入的行一并回滚。
     * </p>
     */
    public ResponseDTO imp(MultipartFile file) {
        List<DocsImportRow> rows;
        try {
            rows = EasyExcelUtil.readWithHeadCheck(file.getInputStream(),
                    DocsImportRow.class, DocsImportRow.REQUIRED_HEADS);
        } catch (ExcelDataConvertException e) {
            throw new ServiceException(BusinessStatusEnum.DATA_IMPORT_ERROR.getCode(),
                    "导入失败：第 " + (e.getRowIndex() + 1) + " 行内容无法识别，请检查该行格式");
        } catch (IllegalArgumentException e) {
            throw new ServiceException(BusinessStatusEnum.DATA_IMPORT_ERROR.getCode(),
                    "导入失败：" + e.getMessage());
        } catch (IOException e) {
            throw new ServiceException(BusinessStatusEnum.FILE_READ_ERROR.getCode(), "导入失败：文件读取失败");
        }

        // 预取已有存储路径与相关员工，避免逐行查库
        Set<String> existingNames = loadExistingNames(rows);
        Map<Integer, Staff> staffMap = loadStaff(rows);

        int successCount = 0;
        List<DocsImportResult.RowError> errors = new ArrayList<>();
        Set<String> seenInFile = new HashSet<>();
        for (DocsImportRow row : rows) {
            if (isBlankRow(row)) {
                continue;
            }
            // 行号由读取逻辑回填，表头行数不固定（首行标题或首行表头都能识别）
            int rowNum = row.getRowNum() == null ? 0 : row.getRowNum();
            String error = validateRow(row, existingNames, seenInFile, staffMap);
            if (error != null) {
                errors.add(new DocsImportResult.RowError(rowNum, error));
                continue;
            }
            try {
                save(toDocs(row));
                successCount++;
                seenInFile.add(row.getName());
            } catch (DuplicateKeyException e) {
                // 预查之后被并发写入，唯一键兜底
                errors.add(new DocsImportResult.RowError(rowNum, "存储路径已存在"));
            } catch (DataIntegrityViolationException e) {
                // 数据库层拒绝（长度、取值越界等），只回业务语义
                errors.add(new DocsImportResult.RowError(rowNum, "数据不合法，未写入"));
            }
        }

        int failedCount = errors.size();
        if (successCount == 0 && failedCount == 0) {
            throw new ServiceException(BusinessStatusEnum.DATA_IMPORT_ERROR.getCode(),
                    "导入失败：表格中没有可导入的数据");
        }
        if (successCount == 0) {
            throw new ServiceException(BusinessStatusEnum.DATA_IMPORT_ERROR.getCode(),
                    "导入失败：" + errors.get(0).getMessage()
                            + (failedCount > 1 ? "（共 " + failedCount + " 行有误）" : ""));
        }

        DocsImportResult result = new DocsImportResult();
        result.setSuccessCount(successCount);
        result.setFailedCount(failedCount);
        result.setErrors(errors.size() > MAX_ERROR_DETAILS ? errors.subList(0, MAX_ERROR_DETAILS) : errors);
        return Response.success(result);
    }

    /** 行级校验，返回 null 表示通过 */
    private String validateRow(DocsImportRow row, Set<String> existingNames,
                               Set<String> seenInFile, Map<Integer, Staff> staffMap) {
        String name = trimToNull(row.getName());
        if (name == null) {
            return "存储路径不能为空";
        }
        if (name.length() > 200) {
            return "存储路径超过 200 字符";
        }
        String oldName = trimToNull(row.getOldName());
        if (oldName != null && oldName.length() > 200) {
            return "原名称超过 200 字符";
        }
        String type = trimToNull(row.getType());
        if (type != null && type.length() > 10) {
            return "类型超过 10 字符";
        }
        if (trimToNull(row.getRemark()) != null && row.getRemark().trim().length() > 200) {
            return "备注超过 200 字符";
        }
        String sizeText = trimToNull(row.getSize());
        if (sizeText != null) {
            try {
                if (Long.parseLong(sizeText) < 0) {
                    return "大小不能为负数";
                }
            } catch (NumberFormatException e) {
                return "大小必须是整数：" + sizeText;
            }
        }
        String staffIdText = trimToNull(row.getStaffId());
        if (staffIdText != null) {
            Integer staffId;
            try {
                staffId = Integer.parseInt(staffIdText);
            } catch (NumberFormatException e) {
                return "上传者id 必须是整数：" + staffIdText;
            }
            if (!staffMap.containsKey(staffId)) {
                return "上传者 id=" + staffId + " 不存在";
            }
        }
        if (existingNames.contains(name)) {
            return "存储路径已存在";
        }
        if (!seenInFile.add(name)) {
            return "存储路径在文件内重复";
        }
        return null;
    }

    /** 把校验通过的导入行转成实体；Excel 导入是登记已有对象，不写压缩与哈希字段 */
    private Docs toDocs(DocsImportRow row) {
        String oldName = trimToNull(row.getOldName());
        String type = trimToNull(row.getType());
        if (type == null && oldName != null) {
            type = FileUtil.extName(oldName);
        }
        String sizeText = trimToNull(row.getSize());
        String staffIdText = trimToNull(row.getStaffId());
        return new Docs()
                .setName(row.getName().trim())
                .setOldName(oldName)
                .setType(type)
                .setSize(sizeText == null ? null : Long.parseLong(sizeText))
                .setStaffId(staffIdText == null ? null : Integer.parseInt(staffIdText))
                .setRemark(trimToNull(row.getRemark()));
    }

    /** 预取文件中出现的、库里已存在的存储路径，分批查询避免 IN 过长 */
    private Set<String> loadExistingNames(List<DocsImportRow> rows) {
        List<String> names = rows.stream()
                .map(DocsImportRow::getName)
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(name -> !name.isEmpty())
                .distinct()
                .collect(Collectors.toList());
        Set<String> existing = new HashSet<>();
        for (int from = 0; from < names.size(); from += QUERY_BATCH_SIZE) {
            int to = Math.min(from + QUERY_BATCH_SIZE, names.size());
            list(new QueryWrapper<Docs>().select("name").in("name", names.subList(from, to)))
                    .forEach(doc -> existing.add(doc.getName()));
        }
        return existing;
    }

    /** 预取文件中出现的上传者，分批查询 */
    private Map<Integer, Staff> loadStaff(List<DocsImportRow> rows) {
        List<Integer> staffIds = rows.stream()
                .map(DocsImportRow::getStaffId)
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(id -> !id.isEmpty())
                .map(id -> {
                    try {
                        return Integer.parseInt(id);
                    } catch (NumberFormatException e) {
                        return null;   // 格式错误的行在 validateRow 中单独报错
                    }
                })
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        Map<Integer, Staff> staffMap = new HashMap<>();
        for (int from = 0; from < staffIds.size(); from += QUERY_BATCH_SIZE) {
            int to = Math.min(from + QUERY_BATCH_SIZE, staffIds.size());
            staffMapper.selectBatchIds(staffIds.subList(from, to))
                    .forEach(staff -> staffMap.put(staff.getId(), staff));
        }
        return staffMap;
    }

    private boolean isBlankRow(DocsImportRow row) {
        return trimToNull(row.getName()) == null
                && trimToNull(row.getOldName()) == null
                && trimToNull(row.getType()) == null
                && trimToNull(row.getSize()) == null
                && trimToNull(row.getStaffId()) == null
                && trimToNull(row.getRemark()) == null;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 每日凌晨 4:00 清理无 DB 引用的孤儿文件。
     *
     * <p>「有引用」指对象键出现在 sys_docs.name 或 sys_staff.avatar（头像直传只写对象、
     * 不建 sys_docs 行）中。知识库文档（kb/ 前缀）、分片上传目录与异步任务产物各有独立清理任务，
     * 本任务不越界处理——新增模块的存储前缀需同样登记到 {@code MANAGED_ELSEWHERE_PREFIXES}。</p>
     *
     * <p>文件需满足：最后修改时间超过 24 小时且对象键不在上述引用集合中。</p>
     */
    @Scheduled(cron = "0 0 4 * * ?")
    public void cleanOrphanDocsFiles() {
        Set<String> referencedKeys = list().stream()
                .map(Docs::getName)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(HashSet::new));
        staffMapper.selectList(new QueryWrapper<Staff>().select("avatar")
                        .isNotNull("avatar").ne("avatar", ""))
                .stream().map(Staff::getAvatar).forEach(referencedKeys::add);

        long cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000;

        for (String key : storageService.listKeys()) {
            if (referencedKeys.contains(key) || isManagedElsewhere(key)) {
                continue;
            }
            Date lastModified = storageService.getLastModified(key);
            if (lastModified != null && lastModified.getTime() > cutoff) {
                continue;
            }
            storageService.delete(key);
            log.info("清理孤儿文件: {}", key);
        }
    }

    /** 该前缀下对象由其它清理任务负责，孤儿清理跳过 */
    private boolean isManagedElsewhere(String key) {
        for (String prefix : MANAGED_ELSEWHERE_PREFIXES) {
            if (key.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
