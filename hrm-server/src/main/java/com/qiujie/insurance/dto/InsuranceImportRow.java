package com.qiujie.insurance.dto;

import com.alibaba.excel.annotation.ExcelIgnore;
import com.alibaba.excel.annotation.ExcelProperty;
import com.qiujie.util.EasyExcelUtil;
import com.qiujie.util.ExcelRatioStringConverter;
import lombok.Data;

import java.util.Set;

/**
 * 五险一金导入 Excel 行。
 *
 * <p>所有字段统一声明为 {@code String}：导入允许部分行不合法时逐行跳过，
 * 若让 EasyExcel 直接转成数字类型，单格格式错误会抛出转换异常并中断整表读取。
 * 数值由导入逻辑在行级校验中解析，解析失败只跳过该行。</p>
 *
 * <p>表头按 {@code @ExcelProperty} 名称匹配，列顺序可变，多出的列被忽略。
 * 只收人工可填的列：员工按工号匹配，城市按名称匹配，各项缴费额由服务端推导，
 * 因此导出的文件可以直接改了再导回。</p>
 *
 * @author qiujie
 */
@Data
public class InsuranceImportRow implements EasyExcelUtil.RowNumberAware {

    /** Excel 行号，由读取逻辑回填，仅用于错误定位 */
    @ExcelIgnore
    private Integer rowNum;

    /** 员工工号，必填：工号由系统生成且唯一，可唯一标识员工 */
    @ExcelProperty("员工工号")
    private String code;

    @ExcelProperty("城市")
    private String cityName;

    @ExcelProperty("社保基数")
    private String socialBase;

    @ExcelProperty(value = "工伤保险企业缴纳比例", converter = ExcelRatioStringConverter.class)
    private String comInjuryRate;

    @ExcelProperty("公积金基数")
    private String houseBase;

    @ExcelProperty(value = "公积金个人缴纳比例", converter = ExcelRatioStringConverter.class)
    private String perHouseRate;

    @ExcelProperty(value = "公积金企业缴纳比例", converter = ExcelRatioStringConverter.class)
    private String comHouseRate;

    @ExcelProperty("社保备注")
    private String socialRemark;

    @ExcelProperty("公积金备注")
    private String houseRemark;

    /** 导入时必需的表头：没有工号与基数就无法确定员工与推导费用 */
    public static final Set<String> REQUIRED_HEADS =
            Set.of("员工工号", "城市", "社保基数", "公积金基数", "公积金个人缴纳比例", "公积金企业缴纳比例");
}
