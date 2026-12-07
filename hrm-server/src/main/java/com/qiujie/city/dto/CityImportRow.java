package com.qiujie.city.dto;

import com.alibaba.excel.annotation.ExcelIgnore;
import com.alibaba.excel.annotation.ExcelProperty;
import com.qiujie.util.EasyExcelUtil;
import com.qiujie.util.ExcelRatioStringConverter;
import lombok.Data;

import java.util.Set;

/**
 * 参保城市导入 Excel 行。
 *
 * <p>所有字段声明为 {@code String}，由导入逻辑逐行解析：单格格式错误只跳过该行，
 * 不会因 EasyExcel 转换异常中断整表读取。</p>
 *
 * <p>表头按 {@code @ExcelProperty} 名称匹配，列顺序可变。社保与公积金的基数上下限
 * 不参与导入，由平均月工资与最低月工资按固定规则推导，与弹窗里的自动计算一致。</p>
 *
 * @author qiujie
 */
@Data
public class CityImportRow implements EasyExcelUtil.RowNumberAware {

    /** Excel 行号，由读取逻辑回填，仅用于错误定位 */
    @ExcelIgnore
    private Integer rowNum;

    @ExcelProperty("城市")
    private String name;

    @ExcelProperty("职工上年度平均月工资")
    private String averageSalary;

    @ExcelProperty("职工上年度最低月工资")
    private String lowerSalary;

    @ExcelProperty(value = "养老保险个人缴费比例", converter = ExcelRatioStringConverter.class)
    private String perPensionRate;

    @ExcelProperty(value = "养老保险企业缴费比例", converter = ExcelRatioStringConverter.class)
    private String comPensionRate;

    @ExcelProperty(value = "医疗保险个人缴费比例", converter = ExcelRatioStringConverter.class)
    private String perMedicalRate;

    @ExcelProperty(value = "医疗保险企业缴费比例", converter = ExcelRatioStringConverter.class)
    private String comMedicalRate;

    @ExcelProperty(value = "失业保险个人缴费比例", converter = ExcelRatioStringConverter.class)
    private String perUnemploymentRate;

    @ExcelProperty(value = "失业保险企业缴费比例", converter = ExcelRatioStringConverter.class)
    private String comUnemploymentRate;

    @ExcelProperty(value = "生育保险企业缴费比例", converter = ExcelRatioStringConverter.class)
    private String comMaternityRate;

    @ExcelProperty("备注")
    private String remark;

    /** 导入时必需的表头 */
    public static final Set<String> REQUIRED_HEADS = Set.of(
            "城市", "职工上年度平均月工资", "职工上年度最低月工资",
            "养老保险个人缴费比例", "养老保险企业缴费比例",
            "医疗保险个人缴费比例", "医疗保险企业缴费比例",
            "失业保险个人缴费比例", "失业保险企业缴费比例",
            "生育保险企业缴费比例");
}
