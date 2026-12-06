package com.qiujie.overtime.vo;

import com.alibaba.excel.annotation.ExcelIgnore;
import com.alibaba.excel.annotation.ExcelProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serializable;

/**
 * @Author qiujie
 * @Date 2022/4/7
 * @Version 1.0
 */

@Data
public class OvertimeMonthVO implements Serializable {


    private static final long serialVersionUID = 1L;

    /** 仅用于前端定位员工，不参与导出（否则 EasyExcel 会把未标注字段名追加成两列 ID） */
    @ExcelIgnore
    @Schema(description = "员工id")
    private Integer staffId;

    @ExcelIgnore
    @Schema(description = "部门id")
    private Integer deptId;

    @ExcelProperty("员工工号")
    @Schema(description = "员工工号")
    private String code;

    @ExcelProperty("员工姓名")
    @Schema(description = "员工姓名")
    private String name;

    @ExcelProperty("电话")
    @Schema(description = "电话")
    private String phone;

    @ExcelProperty("地址")
    @Schema(description = "地址")
    private String address;

    @ExcelProperty("部门")
    @Schema(description = "部门")
    private String deptName;

    @ExcelProperty("加班次数")
    private Integer overtimeTimes;

    @ExcelProperty("调休天数")
    private Integer timeOffDays;
}
