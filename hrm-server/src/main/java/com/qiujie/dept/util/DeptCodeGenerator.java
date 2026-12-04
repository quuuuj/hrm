package com.qiujie.dept.util;

import cn.hutool.core.util.IdUtil;

/**
 * 部门编码生成器。
 *
 * <p>编码形如 {@code DEPT_482913}：前缀加雪花 id 的末 6 位。雪花 id 是 64 位长整型，
 * 取模 6 位后仍然随时间单调变化、重复概率极低；对用户来说比 19 位数字好念好记。</p>
 *
 * <p>6 位只有 100 万种取值，碰撞概率随部门数量增长：写入前由调用方探测库中是否已存在，
 * 库端的 {@code uk_dept_code_active} 唯一索引作为最后一道保证。</p>
 *
 * @author qiujie
 */
public final class DeptCodeGenerator {

    /** 与 sys_dept.code 的列宽一致 */
    public static final int MAX_CODE_LENGTH = 20;

    private static final String PREFIX = "DEPT_";

    /** 后缀位数 */
    private static final int SUFFIX_DIGITS = 6;

    /** 后缀取值范围 */
    private static final long SUFFIX_MODULUS = 1_000_000L;

    /** 撞码重试次数：6 位空间对部门量级足够，超过说明有人在灌数据 */
    private static final int MAX_ATTEMPTS = 5;

    private DeptCodeGenerator() {
    }

    /**
     * 生成一个候选编码。碰撞检查由调用方完成——生成器本身不去查库，
     * 避免它和 DeptService 的读写顺序纠缠。
     */
    public static String next() {
        return PREFIX + String.format("%0" + SUFFIX_DIGITS + "d",
                IdUtil.getSnowflakeNextId() % SUFFIX_MODULUS);
    }

    /**
     * 用候选生成器反复生成，直到 {@code isAvailable} 返回 true。
     *
     * @param isAvailable 编码是否可用（库中不存在）
     * @return 可用编码
     * @throws IllegalStateException 连续多次都撞码，说明生成器或探测器出了问题
     */
    public static String nextAvailable(java.util.function.Predicate<String> isAvailable) {
        for (int i = 0; i < MAX_ATTEMPTS; i++) {
            String code = next();
            if (isAvailable.test(code)) {
                return code;
            }
        }
        throw new IllegalStateException("部门编码连续 " + MAX_ATTEMPTS + " 次生成失败，请稍后重试");
    }
}
