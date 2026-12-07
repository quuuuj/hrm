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
 * <p>本转换器把样式为百分比的数值还原成小数（8% → 0.08，8.5% → 0.085）；文本形式
 * 「8%」「8％」同样还原；其余内容原样返回，交由调用方的行级校验判断是否合法。</p>
 *
 * <p>实现上不使用 {@link ReadCellData#getNumberValue()}，而用
 * {@link ReadCellData#getOriginalNumberValue()}：EasyExcel 对每行的单元格只解析一次，
 * 之后复用同一份数据，排在后面的字段拿到的是前一个字段换算后的结果。读取原值可以避免这种串味。</p>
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

    /** 百分比样式中数值与显示值之间的换算基准 */
    private static final BigDecimal PERCENT = new BigDecimal("100");

    /** 读小数最多保留的位数，避免 0.07000000000000001 这类浮点误差被原样写进库 */
    private static final int MAX_SCALE = 12;

    /** 单元格格式中的百分号，排除引号里的字面文本 */
    private static final Pattern PERCENT_FORMAT = Pattern.compile("%");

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
        if (number.signum() != 0 && isPercentStyle(cellData)) {
            number = number.divide(PERCENT);
        }
        return number.setScale(MAX_SCALE, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    @Override
    public WriteCellData<?> convertToExcelData(WriteConverterContext<String> context) {
        return new WriteCellData<>(context == null ? null : context.getValue());
    }

    private static boolean isPercentStyle(ReadCellData<?> cellData) {
        if (cellData.getDataFormatData() == null) {
            return false;
        }
        String format = cellData.getDataFormatData().getFormat();
        return format != null && PERCENT_FORMAT.matcher(stripQuoted(format)).find();
    }

    /** 去掉格式串里被引号包裹的字面文本，避免把 "% 完成" 这类文字里的百分号当成百分比格式 */
    private static String stripQuoted(String format) {
        StringBuilder result = new StringBuilder();
        boolean quoted = false;
        for (char ch : format.toCharArray()) {
            if (ch == '"') {
                quoted = !quoted;
                continue;
            }
            if (!quoted) {
                result.append(ch);
            }
        }
        return result.toString();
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
