package com.qiujie.util;

import com.alibaba.excel.converters.Converter;
import com.alibaba.excel.converters.ReadConverterContext;
import com.alibaba.excel.converters.WriteConverterContext;
import com.alibaba.excel.metadata.data.ReadCellData;
import com.alibaba.excel.metadata.data.WriteCellData;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 比例列的字符串转换器，供导入 DTO 的字段使用（{@code @ExcelProperty(converter = ...)}）。
 *
 * <p>比例通常以百分比录入，单元格里存的是 0.08 这样的小数，显示为 8%。若用默认的字符串
 * 转换器，读到的是按单元格格式排版后的文本「8%」，十进制解析失败，整行被跳过。</p>
 *
 * <p>本转换器把文本形式的百分比还原成小数（「8%」→ 0.08，「8.5%」→ 0.085）；
 * 数值单元格原样返回，交由调用方的行级校验判断是否合法。</p>
 *
 * <p>数值一律取 {@link ReadCellData#getOriginalNumberValue()}，不能用
 * {@link ReadCellData#getNumberValue()}：后者是 EasyExcel 按单元格格式及前置字段
 * 处理后的结果，百分比样式的 0.08 已被换算成 8。原值不受单元格格式影响，而百分比样式的
 * 格子存的就是 0.08、只是显示成 8%，所以原值直接当作小数返回，不能再除以 100；
 * 只有文本「8%」这种把百分号写进内容的单元格才需要换算。</p>
 *
 * <p>注意 EasyExcel 3.3.4 在按字段配置转换器时，写操作也会走进 {@link #convertToJavaData}，
 * 因此读取方法必须容忍入参为 null（写路径传进来的就是 null），否则导出时会抛空指针。</p>
 *
 * <p>导出时照常写出数值，百分比样式由 {@code @ExcelProperty} 的 {@code format} 指定，
 * 不能在这里拼上百分号，否则数值会变成文本。</p>
 *
 * @author qiujie
 */
public class ExcelRatioStringConverter implements Converter<String> {

    /** 文本「8%」换算成小数的基准 */
    private static final BigDecimal PERCENT = new BigDecimal("100");

    /** 读小数最多保留的位数，避免 0.07000000000000001 这类浮点误差被原样写进库 */
    private static final int MAX_SCALE = 12;

    /** 文本形式的百分比：8%、8.5％ */
    private static final Pattern TEXT_PERCENT = Pattern.compile("^(-?\\d+(\\.\\d+)?)\\s*[%％]$");

    @Override
    public Class<String> supportJavaTypeKey() {
        return String.class;
    }

    /** 读取单元格 */
    @Override
    public String convertToJavaData(ReadConverterContext<?> context) {
        ReadCellData<?> cellData = context == null ? null : context.getReadCellData();
        if (cellData == null) {
            return null;
        }
        BigDecimal number = cellData.getOriginalNumberValue();
        if (number == null) {
            String text = cellData.getStringValue();
            return text == null ? null : normalizePercentText(text);
        }
        // 数值单元格存的就是小数本身，百分比样式只影响显示（getNumberValue 才带样式换算），原值直接返回
        return number.setScale(MAX_SCALE, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    @Override
    public WriteCellData<?> convertToExcelData(WriteConverterContext<String> context) {
        return new WriteCellData<>(context == null ? null : context.getValue());
    }

    private static String normalizePercentText(String text) {
        String trimmed = text.trim();
        Matcher matcher = TEXT_PERCENT.matcher(trimmed);
        if (!matcher.matches()) {
            return trimmed;
        }
        return new BigDecimal(matcher.group(1))
                .divide(PERCENT)
                .setScale(6, RoundingMode.HALF_UP)
                .stripTrailingZeros()
                .toPlainString();
    }
}
