package com.qiujie.staff.dto;

import com.alibaba.excel.annotation.ExcelProperty;
import lombok.Data;

import java.util.Date;

/**
 * 员工导入 Excel 行。
 *
 * <p>字段与导入模板的表头一一对应，由 EasyExcel 按表头名称匹配，列顺序可变；
 * 多出的列（如导出文件里的「年龄」）会被忽略。工号不参与导入，由系统按员工 id 生成。</p>
 *
 * <p>刻意不使用 {@code Staff} 实体：实体带 {@code @Accessors(chain = true)}，
 * setter 返回自身而非 void，EasyExcel 无法回填字段；实体生日类型是 {@code java.sql.Date}，
 * EasyExcel 也没有对应的转换器。本 DTO 用普通 setter 与 {@code java.util.Date}。</p>
 *
 * @author qiujie
 */
@Data
public class StaffImportRow {

    @ExcelProperty("姓名")
    private String name;

    @ExcelProperty("地址")
    private String address;

    @ExcelProperty("部门id")
    private Integer deptId;

    @ExcelProperty("生日")
    private Date birthday;

    @ExcelProperty("电话")
    private String phone;

    @ExcelProperty("备注")
    private String remark;
}