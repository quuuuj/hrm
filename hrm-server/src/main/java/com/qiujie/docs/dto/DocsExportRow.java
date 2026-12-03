package com.qiujie.docs.dto;

import com.alibaba.excel.annotation.ExcelProperty;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.sql.Timestamp;

/**
 * 文件中心 Excel 导出列。
 *
 * <p>刻意不导出主键 {@code id}：导出文件会被用户改完再导回，
 * 带上主键会必然撞主键唯一约束；列名与 {@link DocsImportRow} 的表头保持一致，
 * 用户补上「上传者id」列即可原样导回。</p>
 *
 * @author qiujie
 */
@Data
public class DocsExportRow {

    @ExcelProperty("存储路径")
    private String name;

    @ExcelProperty("原名称")
    private String oldName;

    @ExcelProperty("类型")
    private String type;

    @ExcelProperty("大小(KB)")
    private Long size;

    @ExcelProperty("上传者")
    private String staffName;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    @ExcelProperty("上传时间")
    private Timestamp createTime;

    @ExcelProperty("备注")
    private String remark;
}