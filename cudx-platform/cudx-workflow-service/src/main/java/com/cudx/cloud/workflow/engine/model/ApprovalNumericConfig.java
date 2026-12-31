package com.cudx.cloud.workflow.engine.model;

import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.util.OptionalInt;

/** 审批时长与会签比例的整数配置，发布校验与执行统一按数值精确解析。 */
@Slf4j
public final class ApprovalNumericConfig {

    /** 全票通过的百分比。 */
    public static final int FULL_PERCENT = 100;

    private ApprovalNumericConfig() {
    }

    /**
     * 接受等价整数形式（如 24.0），拒绝截断小数和溢出。
     *
     * @param raw 配置原值
     * @return 可精确表示的整数，未配置或非法时为空
     */
    public static OptionalInt parseInteger(Object raw) {
        if (raw == null) {
            return OptionalInt.empty();
        }
        try {
            return OptionalInt.of(new BigDecimal(raw.toString().trim()).intValueExact());
        } catch (NumberFormatException | ArithmeticException ex) {
            log.debug("审批数值配置无法精确解析为整数", ex);
            return OptionalInt.empty();
        }
    }
}
