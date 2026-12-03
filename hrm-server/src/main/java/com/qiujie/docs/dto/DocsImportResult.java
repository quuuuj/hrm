package com.qiujie.docs.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.List;

/**
 * 文件中心导入结果：成功条数、跳过条数与跳过行的原因。
 *
 * <p>导入采用「坏行跳过、好行照常入库」的语义，因此接口在部分行失败时仍返回成功，
 * 由 {@link #failedCount} 与 {@link #errors} 告知调用方哪些行没有写入。</p>
 *
 * @author qiujie
 */
@Data
public class DocsImportResult {

    /** 成功写入的条数 */
    private int successCount;

    /** 跳过（校验不通过或写库失败）的条数 */
    private int failedCount;

    /** 跳过明细，最多返回前 {@code MAX_ERROR_DETAILS} 条，避免响应体过长 */
    private List<RowError> errors;

    @Data
    @AllArgsConstructor
    public static class RowError {

        /** Excel 行号，表头占第 1 行 */
        private int rowNum;

        private String message;
    }
}