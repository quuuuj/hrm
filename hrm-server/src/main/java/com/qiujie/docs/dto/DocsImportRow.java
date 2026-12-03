package com.qiujie.docs.dto;

import com.alibaba.excel.annotation.ExcelProperty;
import com.qiujie.util.EasyExcelUtil;
import lombok.Data;

import java.util.Set;

/**
 * 文件中心 Excel 导入行。
 *
 * <p>所有字段统一声明为 {@code String}：导入允许多行数据不合法时逐行跳过，
 * 若让 EasyExcel 直接转换成数字类型，单格格式错误（如「大小」填了文字）会抛出
 * 转换异常并中断整表读取，与「坏行跳过、好行照常入库」的语义冲突。
 * 数值字段由导入逻辑在行级校验中解析，解析失败只跳过该行。</p>
 *
 * <p>表头由 {@code @ExcelProperty} 的名称匹配，列顺序可变，多出的列被忽略。</p>
 *
 * @author qiujie
 */
@Data
public class DocsImportRow implements EasyExcelUtil.RowNumberAware {

    /** Excel 行号，由读取逻辑回填，仅用于错误定位 */
    private Integer rowNum;

    /** 存储路径（MinIO 对象键），必填 */
    @ExcelProperty("存储路径")
    private String name;

    @ExcelProperty("原名称")
    private String oldName;

    /** 文件类型，留空时从原名称的后缀推断 */
    @ExcelProperty("类型")
    private String type;

    /** 文件大小，单位 KB */
    @ExcelProperty("大小(KB)")
    private String size;

    @ExcelProperty("上传者id")
    private String staffId;

    @ExcelProperty("备注")
    private String remark;

    /** 导入时必需的表头 */
    public static final Set<String> REQUIRED_HEADS = Set.of("存储路径", "原名称");
}