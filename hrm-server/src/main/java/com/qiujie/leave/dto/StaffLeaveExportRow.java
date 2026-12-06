package com.qiujie.leave.dto;

import com.alibaba.excel.annotation.ExcelProperty;
import com.qiujie.leave.enums.AuditStatusEnum;
import com.qiujie.leave.enums.LeaveEnum;
import lombok.Data;

import java.io.Serializable;
import java.sql.Date;

/**
 * 请假记录导出列。
 *
 * <p>导出面向阅读与归档，员工以姓名与部门标识，不包含主键、员工 id 与工号：
 * 这些内部标识对阅读者无意义。列名同时作为表头，避免导出文件出现英文字段名。</p>
 *
 * <p>时间列取字符串而非 {@code Timestamp}：通用导出工具对时间类型调用 {@code toString()}，
 * 结果带毫秒尾巴（{@code 2026-12-05 10:00:00.0}），因此由调用方格式化后传入。</p>
 *
 * @author qiujie
 */
@Data
public class StaffLeaveExportRow implements Serializable {

    private static final long serialVersionUID = 1L;

    @ExcelProperty("姓名")
    private String name;

    @ExcelProperty("部门")
    private String deptName;

    @ExcelProperty("电话")
    private String phone;

    @ExcelProperty("申请时间")
    private String createTime;

    @ExcelProperty("请假类型")
    private LeaveEnum typeNum;

    @ExcelProperty("开始日期")
    private Date startDate;

    @ExcelProperty("天数")
    private Integer days;

    @ExcelProperty("审核状态")
    private AuditStatusEnum status;

    @ExcelProperty("审批意见")
    private String auditRemark;

    @ExcelProperty("备注")
    private String remark;
}