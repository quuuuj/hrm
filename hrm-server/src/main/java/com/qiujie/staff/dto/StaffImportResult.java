package com.qiujie.staff.dto;

import lombok.Data;

/**
 * 员工导入结果：成功写入的条数与失败原因。
 *
 * @author qiujie
 */
@Data
public class StaffImportResult {

    /** 成功写入的员工数 */
    private int successCount;

    /** 失败（未写入）的行数 */
    private int failedCount;

    /** 失败行汇总，仅列出前几条，避免整表报错时返回体过长 */
    private String errorMessage;

    public static StaffImportResult of(int successCount, int failedCount, String errorMessage) {
        StaffImportResult result = new StaffImportResult();
        result.setSuccessCount(successCount);
        result.setFailedCount(failedCount);
        result.setErrorMessage(errorMessage);
        return result;
    }
}