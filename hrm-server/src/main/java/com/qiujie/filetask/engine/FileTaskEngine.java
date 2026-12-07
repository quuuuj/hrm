package com.qiujie.filetask.engine;

import com.alibaba.excel.EasyExcel;
import com.alibaba.excel.ExcelWriter;
import com.alibaba.excel.annotation.ExcelProperty;
import com.alibaba.excel.context.AnalysisContext;
import com.alibaba.excel.event.AnalysisEventListener;
import com.alibaba.excel.write.metadata.WriteSheet;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.qiujie.common.sse.SseService;
import com.qiujie.filetask.dto.FileTaskErrorExportRow;
import com.qiujie.filetask.entity.FileTask;
import com.qiujie.filetask.entity.FileTaskError;
import com.qiujie.filetask.enums.TaskModuleEnum;
import com.qiujie.filetask.enums.TaskStatusEnum;
import com.qiujie.filetask.enums.TaskTypeEnum;
import com.qiujie.filetask.mapper.FileTaskMapper;
import com.qiujie.filetask.notify.FileTaskNotifier;
import com.qiujie.filetask.service.FileTaskErrorService;
import com.qiujie.filetask.spi.ExportProcessor;
import com.qiujie.filetask.spi.ImportProcessor;
import com.qiujie.filetask.spi.ImportRow;
import com.qiujie.filetask.store.MinioArtifactStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.File;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * 通用异步导入导出引擎：任务生命周期与流式读写。
 * 持有任务的持久化与状态流转（创建、CAS 认领、进度累加、终态结算、SSE 推送），
 * 以及流式读写、缓冲管理、错误文件生成等通用执行逻辑；
 * 具体业务的校验和入库逻辑由各模块通过 ImportProcessor / ExportProcessor 接口提供。
 *
 * @author qiujie
 */
@Service
public class FileTaskEngine {

    private static final Logger log = LoggerFactory.getLogger(FileTaskEngine.class);

    private static final int DB_BATCH_SIZE = 200;
    private static final int IMPORT_BATCH_SIZE = 500;
    private static final int EXPORT_PAGE_SIZE = 500;
    private static final int ERROR_EXPORT_PAGE_SIZE = 1000;

    @Autowired
    private FileTaskMapper fileTaskMapper;

    @Autowired
    private FileTaskErrorService fileTaskErrorService;

    @Autowired
    private MinioArtifactStore artifactStore;

    @Autowired
    private FileTaskNotifier fileTaskNotifier;

    @Autowired
    private SseService sseService;

    // ==================== 任务状态 ====================

    /**
     * 创建任务记录并推送初始状态。
     *
     * @param sourceFilePath 导入任务的源文件 key；导出任务传 null
     * @param queryParams    业务自定义参数，可为 null
     * @return 任务初始快照，状态为 PENDING
     */
    public FileTask create(TaskTypeEnum taskType, TaskModuleEnum module, String fileName,
                           String sourceFilePath, String queryParams, Integer operatorId) {
        FileTask fileTask = new FileTask()
                .setTaskType(taskType)
                .setModule(module)
                .setStatus(TaskStatusEnum.PENDING)
                .setFileName(fileName)
                .setSourceFilePath(sourceFilePath)
                .setQueryParams(queryParams)
                .setTotalCount(0)
                .setProcessedCount(0)
                .setSuccessCount(0)
                .setFailCount(0)
                .setOperatorId(operatorId);
        fileTaskMapper.insert(fileTask);
        pushTaskEvent(fileTask.getId());
        return fileTask;
    }

    public FileTask getById(Long id) {
        return fileTaskMapper.selectById(id);
    }

    public boolean claimRunning(Long id) {
        boolean claimed = fileTaskMapper.claimRunning(id) == 1;
        if (claimed) {
            pushTaskEvent(id);
        }
        return claimed;
    }

    public void setTotalCount(Long id, int total) {
        fileTaskMapper.updateById(new FileTask().setId(id).setTotalCount(total));
    }

    public void increaseProgress(Long id, int total, int processed, int success, int fail) {
        fileTaskMapper.increaseProgress(id, total, processed, success, fail);
        pushTaskEvent(id);
    }

    public void finish(Long id, TaskStatusEnum status) {
        fileTaskMapper.updateById(new FileTask()
                .setId(id)
                .setStatus(status)
                .setFinishTime(Timestamp.valueOf(LocalDateTime.now())));
        pushTaskEvent(id);
    }

    public void fail(Long id, Exception e) {
        fail(id, e == null ? null : e.getMessage());
    }

    public void fail(Long id, String message) {
        if (message != null && message.length() > 1000) {
            message = message.substring(0, 1000);
        }
        fileTaskMapper.updateById(new FileTask()
                .setId(id)
                .setStatus(TaskStatusEnum.FAILED)
                .setFailReason(message)
                .setFinishTime(Timestamp.valueOf(LocalDateTime.now())));
        pushTaskEvent(id);
    }

    public void setResultFile(Long id, String resultFilePath) {
        fileTaskMapper.updateById(new FileTask().setId(id).setResultFilePath(resultFilePath));
    }

    public void setErrorFile(Long id, String errorFilePath) {
        fileTaskMapper.updateById(new FileTask().setId(id).setErrorFilePath(errorFilePath));
    }

    /** 删除任务源文件；源文件 key 为空时忽略。 */
    public void deleteSourceFile(Long taskId) {
        FileTask task = getById(taskId);
        if (task != null && task.getSourceFilePath() != null) {
            artifactStore.delete(task.getSourceFilePath());
        }
    }

    private void pushTaskEvent(Long id) {
        FileTask task = fileTaskMapper.selectById(id);
        if (task != null && task.getOperatorId() != null) {
            sseService.emit(task.getOperatorId(), "task-update", task);
        }
    }

    // ==================== 任务执行 ====================

    /**
     * 与导入 DTO 无关地取当前行的各列文本，用于识别表头。
     * <p>
     * 不绑定 DTO 读取时 EasyExcel 把每个单元格的原始值交给监听器（文本、数字都是原值），
     * 直接转成字符串即可，不受字段类型影响。
     * </p>
     */
    private static Map<Integer, String> rawRowTexts(Map<Integer, Object> row) {
        Map<Integer, String> texts = new HashMap<>();
        if (row == null) {
            return texts;
        }
        row.forEach((index, cell) -> {
            if (cell != null) {
                texts.put(index, cell.toString());
            }
        });
        return texts;
    }

    /**
     * 扫描源文件，返回表头所在行的下标（从 0 开始，可直接用于 {@code headRowNumber}）；找不到返回 null。
     */
    private static Integer findHeaderRow(File sourceFile, Class<?> rowClass) {
        AtomicInteger headerRowIndex = new AtomicInteger(-1);
        EasyExcel.read(sourceFile, new AnalysisEventListener<Map<Integer, Object>>() {
            @Override
            public void invoke(Map<Integer, Object> row, AnalysisContext context) {
                if (headerRowIndex.get() < 0 && isHeaderRow(rowClass, rawRowTexts(row))) {
                    headerRowIndex.set(context.readRowHolder().getRowIndex());
                }
            }

            @Override
            public void doAfterAllAnalysed(AnalysisContext context) {
                // 扫描完毕
            }
        }).headRowNumber(0).sheet().doRead();
        return headerRowIndex.get() < 0 ? null : headerRowIndex.get();
    }

    /**
     * 判断某一行是否是导入模板的表头：交给 DTO 的 {@link ImportRow#isHeaderRow} 按声明的列名比对
     */
    static boolean isHeaderRow(Class<?> rowClass, Map<Integer, String> texts) {
        if (texts.isEmpty()) {
            return false;
        }
        try {
            ImportRow probe = (ImportRow) rowClass.getDeclaredConstructor().newInstance();
            return probe.isHeaderRow(texts);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("导入行类型无法实例化: " + rowClass.getName(), e);
        }
    }

    /** 导入 DTO 声明的列名，找不到表头时用于提示用户正确模板长什么样 */
    private static Set<String> excelHeadNames(Class<?> rowClass) {
        return Arrays.stream(rowClass.getDeclaredFields())
                .map(field -> field.getAnnotation(ExcelProperty.class))
                .filter(Objects::nonNull)
                .flatMap(property -> Arrays.stream(property.value()))
                .filter(name -> name != null && !name.trim().isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * 执行异步导入。
     * 流式读取源文件，每攒够一批行交给 processor 批量处理，任务结算统一在此完成。
     *
     * @param taskId    文件任务ID
     * @param processor 模块导入处理器
     */
    public <T> void runImport(Long taskId, ImportProcessor<T> processor) {
        if (!claimRunning(taskId)) {
            return;
        }
        FileTask task = getById(taskId);
        if (task == null) {
            return;
        }
        File sourceFile = null;
        try {
            sourceFile = artifactStore.resolveSource(task.getSourceFilePath());
            List<T> rows = new ArrayList<>(IMPORT_BATCH_SIZE);
            // 第一遍按原始单元格读取（不绑定 DTO），逐行找到表头。
            // 表头行里的「员工id」落到 Integer 字段会转换失败，所以不能用 DTO 遍历来判断哪行是表头
            Integer headerRowIndex = findHeaderRow(sourceFile, processor.getRowClass());
            if (headerRowIndex == null) {
                // 找不到表头说明模板不对，直接让任务失败，比逐行报「字段为空」更容易定位问题
                fail(taskId, "未找到表头，请确认表格第 1 行或第 2 行是列名（"
                        + String.join("、", excelHeadNames(processor.getRowClass())) + "）");
                return;
            }

            // 第二遍按 DTO 绑定数据，表头本身及之前的标题行、空行由 EasyExcel 跳过
            EasyExcel.read(sourceFile, processor.getRowClass(), new AnalysisEventListener<T>() {
                @Override
                public void invoke(T data, AnalysisContext context) {
                    if (data instanceof ImportRow row) {
                        row.setRowNum(context.readRowHolder().getRowIndex() + 1);
                        rows.add(data);
                        if (rows.size() >= IMPORT_BATCH_SIZE) {
                            processBatch(new ArrayList<>(rows), taskId, processor);
                            rows.clear();
                        }
                    }
                }

                @Override
                public void doAfterAllAnalysed(AnalysisContext context) {
                    if (!rows.isEmpty()) {
                        processBatch(new ArrayList<>(rows), taskId, processor);
                        rows.clear();
                    }
                }
            }).headRowNumber(headerRowIndex + 1).sheet().doRead();

            FileTask finishedTask = getById(taskId);
            if (finishedTask != null && finishedTask.getProcessedCount() != null) {
                // 流式读取完成后回填真实总量，前端进度显示准确
                setTotalCount(taskId, finishedTask.getProcessedCount());
            }
            if (finishedTask != null && finishedTask.getFailCount() != null && finishedTask.getFailCount() > 0) {
                generateErrorFile(taskId);
                finish(taskId, TaskStatusEnum.PARTIAL_SUCCESS);
            } else {
                finish(taskId, TaskStatusEnum.SUCCESS);
            }
        } catch (Exception e) {
            fail(taskId, e);
        } finally {
            deleteTemporaryFile(sourceFile);
            // 所有终态都清理源文件，避免敏感数据长期驻留
            try {
                deleteSourceFile(taskId);
            } catch (Exception e) {
                log.warn("Failed to delete source file: taskId={}", taskId, e);
            }
            fileTaskNotifier.onTaskTerminal(taskId);
        }
    }

    private <T> void processBatch(List<T> rows, Long taskId, ImportProcessor<T> processor) {
        List<FileTaskError> errors = new ArrayList<>();
        processor.processBatch(rows, taskId, errors::add);
        if (!errors.isEmpty()) {
            fileTaskErrorService.saveBatch(errors, DB_BATCH_SIZE);
        }
        increaseProgress(taskId, 0, rows.size(),
                rows.size() - errors.size(), errors.size());
    }

    /**
     * 执行异步导出。
     * 通过 processor 分页查询数据，增量写入 Excel，每页更新进度。
     *
     * @param taskId           文件任务ID
     * @param processor        模块导出处理器
     * @param queryParamsJson  查询参数 JSON
     * @param exportName       导出文件名
     */
    public <T> void runExport(Long taskId, ExportProcessor<T> processor, String queryParamsJson, String exportName) {
        if (!claimRunning(taskId)) {
            return;
        }
        File resultFile = null;
        ExcelWriter excelWriter = null;
        try {
            resultFile = artifactStore.createTaskFile("task-result", exportName);
            excelWriter = EasyExcel.write(resultFile, processor.getRowClass()).build();
            WriteSheet writeSheet = EasyExcel.writerSheet("data").build();
            int current = 1;
            IPage<T> page;
            do {
                page = processor.queryPage(current, EXPORT_PAGE_SIZE, queryParamsJson);
                List<T> list = page.getRecords();
                if (list.isEmpty()) {
                    break;
                }
                excelWriter.write(list, writeSheet);
                if (current == 1) {
                    setTotalCount(taskId, (int) page.getTotal());
                }
                increaseProgress(taskId, 0, list.size(), list.size(), 0);
                current++;
            } while (current <= page.getPages());
            // EasyExcel 在 finish() 时才把缓冲区落盘，必须先关闭 writer 再上传
            excelWriter.finish();
            excelWriter = null;
            setResultFile(taskId, artifactStore.upload(resultFile, "task-result"));
            resultFile = null;
            finish(taskId, TaskStatusEnum.SUCCESS);
        } catch (Exception e) {
            fail(taskId, e);
        } finally {
            try {
                if (excelWriter != null) {
                    excelWriter.finish();
                }
            } finally {
                deleteTemporaryFile(resultFile);
                fileTaskNotifier.onTaskTerminal(taskId);
            }
        }
    }

    private void deleteTemporaryFile(File file) {
        if (file != null && file.isFile() && !file.delete()) {
            file.deleteOnExit();
        }
    }

    /**
     * 汇总任务错误行导出为 Excel，上传后回写错误文件 key。
     * 分批按 id 游标读取，避免一次性把全部错误行载入内存。
     */
    private void generateErrorFile(Long taskId) {
        File errorFile = artifactStore.createTaskFile("task-error", "import-errors.xlsx");
        ExcelWriter excelWriter = EasyExcel.write(errorFile, FileTaskErrorExportRow.class).build();
        try {
            WriteSheet writeSheet = EasyExcel.writerSheet("errors").build();
            long lastId = 0;
            while (true) {
                QueryWrapper<FileTaskError> queryWrapper = new QueryWrapper<>();
                queryWrapper.eq("task_id", taskId).gt("id", lastId)
                        .orderByAsc("id").last("limit " + ERROR_EXPORT_PAGE_SIZE);
                List<FileTaskError> errors = fileTaskErrorService.list(queryWrapper);
                if (errors.isEmpty()) {
                    break;
                }
                List<FileTaskErrorExportRow> rows = errors.stream()
                        .map(error -> new FileTaskErrorExportRow()
                                .setRowNum(error.getRowNum())
                                .setRawData(error.getRawData())
                                .setErrorMessage(error.getErrorMessage()))
                        .collect(Collectors.toList());
                excelWriter.write(rows, writeSheet);
                lastId = errors.get(errors.size() - 1).getId();
            }
        } finally {
            excelWriter.finish();
        }
        String key = artifactStore.upload(errorFile, "task-error");
        setErrorFile(taskId, key);
    }
}
