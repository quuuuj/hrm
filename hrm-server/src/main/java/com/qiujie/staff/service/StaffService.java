package com.qiujie.staff.service;
import com.qiujie.dept.service.DeptService;

import com.alibaba.excel.annotation.ExcelProperty;
import com.alibaba.excel.exception.ExcelDataConvertException;
import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.date.DateUtil;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
import com.qiujie.common.enums.BusinessStatusEnum;
import com.qiujie.dept.entity.Dept;
import com.qiujie.staff.dto.StaffImportResult;
import com.qiujie.staff.dto.StaffImportRow;
import com.qiujie.staff.entity.Staff;
import com.qiujie.staff.mapper.StaffMapper;
import com.qiujie.security.ServiceException;
import com.qiujie.util.EasyExcelUtil;
import com.qiujie.staff.vo.StaffDeptVO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * <p>
 * 服务类
 * </p>
 *
 * @author qiujie
 * @since 2022-01-27
 */

@Service
public class StaffService extends ServiceImpl<StaffMapper, Staff> {

    @Value("${staff.default-password}")
    private String defaultPassword;

    @Autowired
    private DeptService deptService;

    @Autowired
    private StaffMapper staffMapper;

    @Autowired
    private PasswordEncoder passwordEncoder;


    /**
     * 新增
     *
     * @param staff
     * @return ResponseDTO
     */
    public ResponseDTO add(Staff staff) {
        // 必填字段验证
        String error = validateRequired(staff.getName(), staff.getDeptId(), staff.getBirthday());
        if (error != null) {
            return Response.error(error);
        }

        if (save(staff)) {
            // 设置默认密码、工号
            staff.setPassword(passwordEncoder.encode(defaultPassword)).setCode("staff_" + staff.getId());
            updateById(staff);
            return Response.success();
        }
        return Response.error();
    }

    /**
     * 逻辑删除
     *
     * @param id
     * @return
     */
    public ResponseDTO delete(Integer id) {
        if (removeById(id)) {
            return Response.success();
        }
        return Response.error();
    }

    /**
     * 编辑
     *
     * @param staff
     * @return
     */
    public ResponseDTO edit(Staff staff) {
        String error = validateBirthday(staff.getBirthday());
        if (error != null) {
            return Response.error(error);
        }
        if (updateById(staff)) {
            return Response.success();
        }
        return Response.error();
    }

    /**
     * 新增与导入共用的必填校验，返回错误提示；全部通过时返回 null。
     */
    private String validateRequired(String name, Integer deptId, java.util.Date birthday) {
        if (!StringUtils.hasText(name)) {
            return "员工姓名不能为空";
        }
        if (deptId == null) {
            return "所属部门不能为空";
        }
        return validateBirthday(birthday);
    }

    /**
     * 生日不能晚于今天，否则计算年龄会抛异常。
     */
    private String validateBirthday(java.util.Date birthday) {
        if (birthday != null && birthday.getTime() > System.currentTimeMillis()) {
            return "生日不能晚于今天";
        }
        return null;
    }

    /**
     * 判断导入行是否所有字段都为空。
     */
    private boolean isBlank(StaffImportRow row) {
        return !StringUtils.hasText(row.getName())
                && !StringUtils.hasText(row.getAddress())
                && !StringUtils.hasText(row.getPhone())
                && !StringUtils.hasText(row.getRemark())
                && row.getDeptId() == null
                && row.getBirthday() == null;
    }

    /**
     * 从转换异常中取出生效字段对应的 Excel 表头名，取不到时回落为字段名。
     */
    private String resolveColumnName(ExcelDataConvertException e) {
        if (e.getExcelContentProperty() == null || e.getExcelContentProperty().getField() == null) {
            return "未知";
        }
        java.lang.reflect.Field field = e.getExcelContentProperty().getField();
        ExcelProperty excelProperty = field.getAnnotation(ExcelProperty.class);
        if (excelProperty != null && excelProperty.value().length > 0 && !"".equals(excelProperty.value()[0])) {
            return excelProperty.value()[0];
        }
        return field.getName();
    }

    /**
     * 查找
     *
     * @param id
     * @return
     */
    public ResponseDTO query(Integer id) {
        Staff staff = getById(id);
        if (staff != null) {
            return Response.success(staff);
        }
        return Response.error();
    }


    /**
     * 多条件分页查询
     * @param current
     * @param size
     * @param name
     * @param birthday
     * @param deptId
     * @param status
     * @return
     */
    public ResponseDTO list(Integer current, Integer size, String name, String birthday,Integer deptId,Integer status) {
        // 分页构造
        IPage<Staff> pageConfig = new Page<>(current, size);
        QueryWrapper<Staff> wrapper = new QueryWrapper<>();
        if (StringUtils.hasText(name)) {
            wrapper.like("name", name);
        }
        if (birthday != null) {
            wrapper.ge("birthday",birthday);
        }
        if (deptId != null) {
            wrapper.eq("dept_id", deptId);
        }
        if (status != null) {
            wrapper.eq("status", status);
        }
        IPage<Staff> page = page(pageConfig, wrapper);
        List<Staff> records = page.getRecords();

        // 批量查询部门信息，避免 N+1 查询
        List<Integer> deptIds = records.stream()
                .map(Staff::getDeptId)
                .filter(id -> id != null)
                .distinct()
                .collect(Collectors.toList());
        Map<Integer, Dept> deptMap = new HashMap<>();
        if (!deptIds.isEmpty()) {
            List<Dept> depts = this.deptService.listByIds(deptIds);
            deptMap = depts.stream()
                    .collect(Collectors.toMap(Dept::getId, dept -> dept));
        }

        // 组装结果
        List<StaffDeptVO> staffDeptVOList = new ArrayList<>();
        for (Staff record : records) {
            StaffDeptVO staffDeptVO = new StaffDeptVO();
            Dept dept = deptMap.get(record.getDeptId());
            if (dept != null) {
                staffDeptVO.setDeptName(dept.getName());
            }
            if (record.getBirthday() != null) {
                staffDeptVO.setAge(DateUtil.ageOfNow(record.getBirthday()));
            }
            BeanUtil.copyProperties(record, staffDeptVO);
            staffDeptVOList.add(staffDeptVO);
        }
        Map map = new HashMap();
        map.put("pages", page.getPages());
        map.put("total", page.getTotal());
        map.put("list", staffDeptVOList);
        return Response.success(map);
    }

    /**
     * 批量删除
     *
     * @param ids
     * @return
     */
    @Transactional(rollbackFor = Exception.class)
    public ResponseDTO deleteBatch(List<Integer> ids) {
        if (removeBatchByIds(ids)) {
            return Response.success();
        }
        return Response.error();
    }


    /**
     * 数据导出
     *
     * @param response
     * @return
     */
    public void export(HttpServletResponse response, String filename) throws IOException {
        List<StaffDeptVO> list = this.staffMapper.queryStaffDeptVO();
        // 设置员工年龄
        for (StaffDeptVO staffDeptVO : list) {
            if (staffDeptVO.getBirthday() != null) {
                staffDeptVO.setAge(DateUtil.ageOfNow(staffDeptVO.getBirthday()));
            }
        }
        EasyExcelUtil.write(response, list, filename, StaffDeptVO.class);
    }

    /**
     * 数据导入。
     *
     * <p>先整体校验再写入：任一校验失败即抛异常，事务回滚，不会出现「前几行成功、后面失败」的部分导入。
     * 错误按行汇总后一次性返回，方便用户对照表格修改。</p>
     *
     * @param file 导入的 xlsx 文件
     * @return 成功条数；校验失败时抛出 {@link ServiceException}
     */
    @Transactional(rollbackFor = Exception.class)
    public ResponseDTO imp(MultipartFile file) throws IOException {
        InputStream inputStream = file.getInputStream();
        // 不丢空行：错误提示里的行号要和用户在表格里看到的一致
        List<StaffImportRow> rows;
        try {
            rows = EasyExcelUtil.read(inputStream, 1, StaffImportRow.class, false);
        } catch (ExcelDataConvertException e) {
            // 单元格内容无法转成目标类型（例如生日填了「不详」），把行号带出来
            throw new ServiceException(BusinessStatusEnum.DATA_IMPORT_ERROR.getCode(),
                    "导入失败：第 " + (e.getRowIndex() + 1) + " 行「" + resolveColumnName(e) + "」列内容无法识别");
        } catch (IllegalArgumentException e) {
            throw new ServiceException(BusinessStatusEnum.DATA_IMPORT_ERROR.getCode(), "导入失败：" + e.getMessage());
        }

        // 1. 全量校验，把所有问题一次性收集起来
        List<String> errors = new ArrayList<>();
        List<StaffImportRow> dataRows = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            StaffImportRow row = rows.get(i);
            // 空行直接跳过：手工编辑过的表格常留下带格式的空白行，不该算错误
            if (isBlank(row)) {
                continue;
            }
            String error = validateRequired(row.getName(), row.getDeptId(), row.getBirthday());
            if (error != null) {
                // 表头占第 1 行，数据从第 2 行开始
                errors.add("第 " + (i + 2) + " 行：" + error);
                continue;
            }
            dataRows.add(row);
        }
        if (!errors.isEmpty()) {
            throw new ServiceException(BusinessStatusEnum.DATA_IMPORT_ERROR.getCode(),
                    "导入失败，" + errors.size() + " 行数据有误：" + String.join("；", errors));
        }
        if (dataRows.isEmpty()) {
            throw new ServiceException(BusinessStatusEnum.DATA_IMPORT_ERROR.getCode(), "导入失败：表格中没有可导入的数据");
        }

        // 2. 校验通过后统一写入
        for (StaffImportRow row : dataRows) {
            Staff staff = new Staff();
            staff.setName(row.getName());
            staff.setAddress(row.getAddress());
            staff.setDeptId(row.getDeptId());
            // java.util.Date → java.sql.Date，只保留日期部分
            if (row.getBirthday() != null) {
                staff.setBirthday(new java.sql.Date(row.getBirthday().getTime()));
            }
            staff.setPhone(row.getPhone());
            staff.setRemark(row.getRemark());

            if (!save(staff)) {
                throw new ServiceException(BusinessStatusEnum.DATA_IMPORT_ERROR.getCode(), "导入失败，请稍后重试");
            }
            // 工号依赖自增 id，插入后回写；密码用系统默认密码
            staff.setPassword(passwordEncoder.encode(defaultPassword)).setCode("staff_" + staff.getId());
            if (!updateById(staff)) {
                throw new ServiceException(BusinessStatusEnum.DATA_IMPORT_ERROR.getCode(), "导入失败，请稍后重试");
            }
        }
        return Response.success(StaffImportResult.of(dataRows.size(), 0, null));
    }

    // 检查员工的密码
    public ResponseDTO validate(String pwd, Integer id) {
        Staff staff = getById(id);
        if (passwordEncoder.matches(pwd, staff.getPassword())) {
            return Response.success();
        }
        return Response.error();
    }

    public ResponseDTO reset(Staff staff) {
        // MD5加密
        staff.setPassword(passwordEncoder.encode(staff.getPassword()));
        if (updateById(staff)) {
            return Response.success();
        }
        return Response.error();
    }

    /**
     * 获取员工信息
     *
     * @param id
     * @return
     */
    public ResponseDTO queryInfo(Integer id) {
        StaffDeptVO staffInfo = this.staffMapper.queryInfo(id);
        if (staffInfo != null) {
            return Response.success(staffInfo);
        }
        return Response.error();
    }
}
