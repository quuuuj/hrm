package com.qiujie.filetask.spi;

import com.alibaba.excel.annotation.ExcelProperty;

import java.lang.reflect.Field;
import java.util.Map;

/**
 * 导入行 DTO 的行号契约。
 * <p>
 * 引擎读入每一行时回填 Excel 行号，业务校验失败时据此定位原始行。
 * </p>
 */
public interface ImportRow {

    void setRowNum(Integer rowNum);

    /**
     * 判断某一行是否就是本导入模板的表头。
     * <p>
     * 引擎先按原始单元格读一遍，逐行调用本方法定位表头，表头之前的标题行、空行不参与导入。
     * 默认实现比较 DTO 上 {@link ExcelProperty} 声明的列名：只要命中一个列名即视为表头，
     * 这样「第一行表头」和「首行大标题、第二行表头」两种模板都能识别，也不要求列顺序与 DTO 一致。
     * </p>
     *
     * @param raw 该行各列的原始文本（列下标 → 文本），空单元格不在其中
     * @return 该行是否为表头
     */
    default boolean isHeaderRow(Map<Integer, String> raw) {
        if (raw.isEmpty()) {
            return false;
        }
        for (Field field : getClass().getDeclaredFields()) {
            ExcelProperty property = field.getAnnotation(ExcelProperty.class);
            if (property == null) {
                continue;
            }
            for (String headName : property.value()) {
                String expected = headName.trim();
                for (String text : raw.values()) {
                    if (text != null && text.trim().equals(expected)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
