package com.qiujie.insurance.util;

import com.qiujie.city.entity.City;
import com.qiujie.insurance.entity.Insurance;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 五险一金纯计算与校验。
 *
 * <p>个人/企业缴费额由「基数 × 比例合计」推导：社保比例来自参保城市配置，工伤比例由录入决定；
 * 公积金比例由录入决定，城市只约束基数上下限。金额保留三位小数，与 {@code soc_insurance}
 * 各费用列的精度一致。</p>
 *
 * <p>与前端 {@code views/money/insurance} 的自动计算同一口径：前端负责展示，服务端写入前重算，
 * 以服务端结果为准。</p>
 *
 * @author qiujie
 */
public final class InsuranceUtil {

    /** soc_insurance 各费用列的小数位数 */
    private static final int PAY_SCALE = 3;

    /** decimal(10,3) 能容纳的最大金额 */
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999.999");

    private InsuranceUtil() {
    }

    /**
     * 按基数与比例重算四项缴费额并写回入参。
     *
     * @param insurance 待写入的记录，需已含社保基数、工伤比例与公积金比例
     * @param city      参保城市，提供五险各险种比例；为 null 时不改金额
     */
    public static void applyPayroll(Insurance insurance, City city) {
        if (city == null) {
            return;
        }
        if (insurance.getSocialBase() != null) {
            BigDecimal perRate = sum(city.getPerPensionRate(), city.getPerMedicalRate(),
                    city.getPerUnemploymentRate());
            BigDecimal comRate = sum(city.getComPensionRate(), city.getComMedicalRate(),
                    city.getComUnemploymentRate(), city.getComMaternityRate(), insurance.getComInjuryRate());
            insurance.setPerSocialPay(scale(insurance.getSocialBase().multiply(perRate)));
            insurance.setComSocialPay(scale(insurance.getSocialBase().multiply(comRate)));
        }
        if (insurance.getHouseBase() != null) {
            if (insurance.getPerHouseRate() != null) {
                insurance.setPerHousePay(scale(insurance.getHouseBase().multiply(insurance.getPerHouseRate())));
            }
            if (insurance.getComHouseRate() != null) {
                insurance.setComHousePay(scale(insurance.getHouseBase().multiply(insurance.getComHouseRate())));
            }
        }
    }

    /**
     * 校验必填项、取值范围与城市基数区间。
     *
     * @param insurance 待写入记录
     * @param city      参保城市，为 null 时跳过区间校验
     * @return 第一条不满足的规则，全部通过返回 null
     */
    public static String validate(Insurance insurance, City city) {
        if (insurance.getSocialBase() == null) {
            return "社保基数不能为空";
        }
        if (insurance.getHouseBase() == null) {
            return "公积金基数不能为空";
        }
        if (insurance.getComInjuryRate() == null) {
            return "工伤保险企业缴纳比例不能为空";
        }
        if (insurance.getPerHouseRate() == null) {
            return "公积金个人缴纳比例不能为空";
        }
        if (insurance.getComHouseRate() == null) {
            return "公积金企业缴纳比例不能为空";
        }
        String error = checkAmount("社保基数", insurance.getSocialBase());
        if (error != null) {
            return error;
        }
        error = checkAmount("公积金基数", insurance.getHouseBase());
        if (error != null) {
            return error;
        }
        error = checkRate("工伤保险企业缴纳比例", insurance.getComInjuryRate());
        if (error == null) {
            error = checkRate("公积金个人缴纳比例", insurance.getPerHouseRate());
        }
        if (error == null) {
            error = checkRate("公积金企业缴纳比例", insurance.getComHouseRate());
        }
        if (error != null) {
            return error;
        }
        if (city == null) {
            return null;
        }
        error = checkRange("社保基数", insurance.getSocialBase(), city.getSocLowerLimit(), city.getSocUpperLimit());
        if (error != null) {
            return error;
        }
        return checkRange("公积金基数", insurance.getHouseBase(), city.getHouLowerLimit(), city.getHouUpperLimit());
    }

    private static String checkAmount(String name, BigDecimal value) {
        if (value.signum() < 0) {
            return name + "不能为负数";
        }
        if (value.compareTo(MAX_AMOUNT) > 0) {
            return name + "超出可填写范围（上限 " + plain(MAX_AMOUNT) + "）";
        }
        return null;
    }

    private static String checkRate(String name, BigDecimal value) {
        if (value.signum() < 0 || value.compareTo(BigDecimal.ONE) > 0) {
            return name + "应在 0 ~ 1 之间";
        }
        return null;
    }

    private static String checkRange(String name, BigDecimal value, BigDecimal lower, BigDecimal upper) {
        if (lower != null && value.compareTo(lower) < 0) {
            return name + "不能低于参保城市下限 " + plain(lower);
        }
        if (upper != null && value.compareTo(upper) > 0) {
            return name + "不能高于参保城市上限 " + plain(upper);
        }
        return null;
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private static BigDecimal sum(BigDecimal... values) {
        BigDecimal total = BigDecimal.ZERO;
        for (BigDecimal value : values) {
            if (value != null) {
                total = total.add(value);
            }
        }
        return total;
    }

    private static BigDecimal scale(BigDecimal value) {
        return value.setScale(PAY_SCALE, RoundingMode.HALF_UP);
    }
}
