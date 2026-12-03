package com.qiujie.util;

import com.alibaba.excel.EasyExcel;
import com.alibaba.excel.annotation.ExcelIgnore;
import com.alibaba.excel.annotation.ExcelProperty;
import com.alibaba.excel.context.AnalysisContext;
import com.alibaba.excel.event.AnalysisEventListener;
import com.baomidou.mybatisplus.annotation.TableField;
import com.qiujie.common.enums.BaseEnum;

import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * EasyExcel 同步读写工具类，替代 HutoolExcelUtil。
 * 内部使用 EasyExcel 的流式 SAX 解析，内存占用远低于 Hutool 的 DOM 模式。
 *
 * @author qiujie
 */
public class EasyExcelUtil {

    /**
     * 表头缺列。单独定义是为了让调用方能把「表头没对上」和「文件格式不支持」区分开。
     */
    public static class HeadMismatchException extends IllegalArgumentException {

        private final List<String> missingHeads;

        public HeadMismatchException(String message, List<String> missingHeads) {
            super(message);
            this.missingHeads = missingHeads;
        }

        public List<String> getMissingHeads() {
            return missingHeads;
        }
    }

    /** 需要回填 Excel 行号的行对象；行号从 1 开始，含表头行 */
    public interface RowNumberAware {
        void setRowNum(Integer rowNum);
    }

    /** 表头扫描的最大行数：首行标题、第 2 行表头是常见形态，再多说明文件不是这个格式 */
    private static final int MAX_HEAD_SCAN_ROWS = 5;

    /**
     * 同步导出——将数据列表直接写入 HTTP 响应流，浏览器触发下载。
     * 适用于小数据量场景，大数据量请使用 FileTaskEngine 异步导出。
     *
     * @param response HTTP 响应
     * @param data     导出数据列表
     * @param filename 文件名（不含扩展名）
     * @param clazz    Excel 行对应的 DTO/VO 类型
     */
    public static <T> void write(HttpServletResponse response, List<T> data, String filename, Class<T> clazz) throws IOException {
        response.setContentType("application/vnd.ms-excel;charset=utf-8");
        response.setHeader("Content-Disposition",
                "attachment;filename=" + URLEncoder.encode(filename, StandardCharsets.UTF_8) + ".xlsx");
        List<Field> fields = resolveExcelFields(clazz);
        List<List<String>> head = fields.stream()
                .map(field -> Collections.singletonList(resolveHeadName(field)))
                .collect(Collectors.toList());
        List<List<Object>> rows = new ArrayList<>();
        for (T item : data) {
            List<Object> row = new ArrayList<>();
            for (Field field : fields) {
                row.add(readCellValue(item, field));
            }
            rows.add(row);
        }
        EasyExcel.write(response.getOutputStream())
                .head(head)
                .sheet("data")
                .doWrite(rows);
    }

    /**
     * 同步读取 Excel 文件，全部行加载到内存。
     * 适用于小文件（< 1000 行），大文件请使用 FileTaskEngine 异步导入。
     *
     * @param inputStream   Excel 文件输入流
     * @param headRowNumber 表头行号（从 1 开始）
     * @param clazz         Excel 行对应的 DTO 类型
     * @return 解析后的数据列表
     */
    public static <T> List<T> read(InputStream inputStream, int headRowNumber, Class<T> clazz) {
        return read(inputStream, headRowNumber, clazz, true);
    }

    /**
     * 同步读取 Excel，可选择是否忽略空行。
     *
     * <p>需要按行号回报错误时传 {@code ignoreEmptyRow = false}：默认会丢掉空行，
     * 导致表头之后的行号与实际表格对不上（表格中间夹了空行时尤甚）。</p>
     *
     * @param inputStream    Excel 文件输入流
     * @param headRowNumber  表头行号（从 1 开始）
     * @param clazz          Excel 行对应的 DTO 类型
     * @param ignoreEmptyRow 是否丢弃空行
     * @return 解析后的数据列表
     */
    public static <T> List<T> read(InputStream inputStream, int headRowNumber, Class<T> clazz,
                                   boolean ignoreEmptyRow) {
        BufferedInputStream bufferedInputStream = ensureSupportedExcelStream(inputStream);
        List<T> rows = EasyExcel.read(bufferedInputStream)
                .head(clazz)
                .headRowNumber(headRowNumber)
                .ignoreEmptyRow(ignoreEmptyRow)
                .sheet()
                .doReadSync();
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Excel 文件中没有数据行");
        }
        return rows;
    }

    /**
     * 按表头名读取 Excel，并校验必需列是否齐备。
     *
     * <p>表头缺失属于「整个文件不可用」，与「某一行数据有问题」不是一回事：
     * 若允许缺列表头通过，按名称匹配不到字段，每一行都会解析成空对象，
     * 结果是接口提示成功却写入一堆空行。因此这里在读取阶段直接拒绝。</p>
     *
     * <p>不假设表头固定在某一行：从前若干行里找第一行包含全部必需列的行作为表头，
     * 数据从其后一行开始读。这样「首行标题 + 第 2 行表头」与「首行就是表头」两种
     * 常见写法都能识别。</p>
     *
     * @param inputStream    Excel 文件输入流
     * @param clazz          Excel 行对应的 DTO 类型，字段须为 String 且带 {@code @ExcelProperty}
     * @param requiredHeads  必须出现的表头名称
     * @return 解析后的数据行，行号已回填，可能为空列表
     * @throws HeadMismatchException 前若干行内找不到包含必需列的表头
     * @throws IllegalArgumentException 文件格式不支持
     */
    public static <T> List<T> readWithHeadCheck(InputStream inputStream, Class<T> clazz,
                                                Set<String> requiredHeads) {
        BufferedInputStream bufferedInputStream = ensureSupportedExcelStream(inputStream);
        // 不指定 head class，所有行都按单元格原值回调，便于自行定位表头
        // headRowNumber(0)：不把任何行当表头吃掉，表头行本身也要参与扫描
        List<Map<Integer, String>> allRows = new ArrayList<>();
        EasyExcel.read(bufferedInputStream, new AnalysisEventListener<Map<Integer, String>>() {
            @Override
            public void invoke(Map<Integer, String> data, AnalysisContext context) {
                allRows.add(data);
            }

            @Override
            public void doAfterAllAnalysed(AnalysisContext context) {
                // 行已收集完毕，无需额外处理
            }
        }).headRowNumber(0).sheet().doRead();

        int headRowIndex = -1;
        Map<String, Integer> headIndexByName = new HashMap<>();
        for (int i = 0; i < Math.min(allRows.size(), MAX_HEAD_SCAN_ROWS); i++) {
            Map<String, Integer> candidate = indexHeads(allRows.get(i));
            if (candidate.keySet().containsAll(requiredHeads)) {
                headRowIndex = i;
                headIndexByName = candidate;
                break;
            }
        }
        if (headRowIndex < 0) {
            Set<String> seen = allRows.isEmpty() ? Set.of() : indexHeads(allRows.get(0)).keySet();
            List<String> missing = requiredHeads.stream()
                    .filter(head -> !seen.contains(head))
                    .collect(Collectors.toList());
            throw new HeadMismatchException(
                    "表头不匹配，缺少列：" + String.join("、", missing)
                            + (seen.isEmpty() ? "" : "（当前表头：" + String.join("、", seen) + "）"),
                    missing);
        }

        Map<String, Field> fieldByHead = resolveExcelProperties(clazz);
        List<T> rows = new ArrayList<>();
        for (int i = headRowIndex + 1; i < allRows.size(); i++) {
            Map<Integer, String> raw = allRows.get(i);
            T row = newInstance(clazz);
            for (Map.Entry<String, Field> entry : fieldByHead.entrySet()) {
                Integer columnIndex = headIndexByName.get(entry.getKey());
                if (columnIndex == null) {
                    continue;
                }
                String value = raw.get(columnIndex);
                if (value == null) {
                    continue;
                }
                try {
                    entry.getValue().set(row, value);
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException("回填 Excel 字段失败: " + entry.getValue().getName(), e);
                }
            }
            int rowNum = i + 1;   // Excel 行号从 1 开始
            if (row instanceof RowNumberAware aware) {
                aware.setRowNum(rowNum);
            }
            rows.add(row);
        }
        return rows;
    }

    /** 表头名 → 列下标 */
    private static Map<String, Integer> indexHeads(Map<Integer, String> row) {
        Map<String, Integer> result = new HashMap<>();
        row.forEach((index, name) -> {
            if (name != null && !name.trim().isEmpty()) {
                result.putIfAbsent(name.trim(), index);
            }
        });
        return result;
    }

    /** {@code @ExcelProperty} 名称 → 字段 */
    private static Map<String, Field> resolveExcelProperties(Class<?> clazz) {
        Map<String, Field> result = new HashMap<>();
        for (Field field : clazz.getDeclaredFields()) {
            ExcelProperty property = field.getAnnotation(ExcelProperty.class);
            if (property == null || property.value().length == 0) {
                continue;
            }
            field.setAccessible(true);
            result.put(property.value()[0], field);
        }
        return result;
    }

    private static <T> T newInstance(Class<T> clazz) {
        try {
            return clazz.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("无法创建 Excel 行对象: " + clazz.getName(), e);
        }
    }

    private static BufferedInputStream ensureSupportedExcelStream(InputStream inputStream) {
        BufferedInputStream bufferedInputStream = inputStream instanceof BufferedInputStream
                ? (BufferedInputStream) inputStream
                : new BufferedInputStream(inputStream);
        try {
            bufferedInputStream.mark(4);
            byte[] header = new byte[4];
            int len = bufferedInputStream.read(header);
            bufferedInputStream.reset();
            if (len < 4 || header[0] != 0x50 || header[1] != 0x4B) {
                throw new IllegalArgumentException("仅支持 xlsx 格式，请将文件另存为 xlsx 后重试");
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("Excel 文件读取失败", e);
        }
        return bufferedInputStream;
    }

    private static List<Field> resolveExcelFields(Class<?> clazz) {
        Field[] declaredFields = clazz.getDeclaredFields();
        boolean hasExcelProperty = false;
        for (Field field : declaredFields) {
            if (field.isAnnotationPresent(ExcelProperty.class)) {
                hasExcelProperty = true;
                break;
            }
        }
        List<Field> fields = new ArrayList<>();
        for (Field field : declaredFields) {
            if (shouldSkipField(field, hasExcelProperty)) {
                continue;
            }
            field.setAccessible(true);
            fields.add(field);
        }
        return fields;
    }

    private static boolean shouldSkipField(Field field, boolean onlyAnnotated) {
        int modifiers = field.getModifiers();
        if (Modifier.isStatic(modifiers) || Modifier.isTransient(modifiers) || field.isAnnotationPresent(ExcelIgnore.class)) {
            return true;
        }
        if (onlyAnnotated && !field.isAnnotationPresent(ExcelProperty.class)) {
            return true;
        }
        TableField tableField = field.getAnnotation(TableField.class);
        return tableField != null && !tableField.exist();
    }

    private static String resolveHeadName(Field field) {
        ExcelProperty excelProperty = field.getAnnotation(ExcelProperty.class);
        if (excelProperty != null && excelProperty.value().length > 0 && !"".equals(excelProperty.value()[0])) {
            return excelProperty.value()[0];
        }
        return field.getName();
    }

    private static Object readCellValue(Object item, Field field) {
        try {
            Object value = field.get(item);
            if (value instanceof BaseEnum) {
                return ((BaseEnum<?>) value).getMessage();
            }
            if (value instanceof Enum) {
                return ((Enum<?>) value).name();
            }
            if (value instanceof java.sql.Date || value instanceof java.sql.Timestamp) {
                return value.toString();
            }
            return value;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Failed to read Excel field: " + field.getName(), e);
        }
    }
}
