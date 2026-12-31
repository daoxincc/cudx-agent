package com.cudx.cloud.job.scheduler;

import com.cudx.cloud.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ScheduleTimeCalculator} 调度表达式校验与触发时间计算单元测试。
 */
class ScheduleTimeCalculatorTest {

    private final ScheduleTimeCalculator calculator = new ScheduleTimeCalculator();

    @Test
    void validate_acceptsValidCronFixRateAndOnceFormats() {
        assertDoesNotThrow(() -> calculator.validate("CRON", "0 */5 * * * ?"));
        assertDoesNotThrow(() -> calculator.validate("", "0 0 2 * * ?"));
        assertDoesNotThrow(() -> calculator.validate("FIX_RATE", "30"));
        assertDoesNotThrow(() -> calculator.validate("ONCE", "2099-01-01 12:00:00"));
        assertDoesNotThrow(() -> calculator.validate("ONCE", "2099-01-01T12:00:00+08:00"));
    }

    @Test
    void validate_rejectsInvalidScheduleInputs() {
        assertThrows(BusinessException.class, () -> calculator.validate("CRON", " "));
        assertThrows(BusinessException.class, () -> calculator.validate("UNKNOWN", "0 0 * * * ?"));
        assertThrows(BusinessException.class, () -> calculator.validate("CRON", "not-a-cron"));
        assertThrows(BusinessException.class, () -> calculator.validate("FIX_RATE", "0"));
        assertThrows(BusinessException.class, () -> calculator.validate("FIX_RATE", "abc"));
        assertThrows(BusinessException.class, () -> calculator.validate("ONCE", "2099/01/01"));
    }

    @Test
    void computeNext_handlesCronFixRateAndOnce() {
        OffsetDateTime base = OffsetDateTime.of(2026, 6, 1, 10, 0, 0, 0, ZoneOffset.ofHours(8));

        OffsetDateTime cronNext = calculator.computeNext("CRON", "0 */10 * * * ?", base);
        assertEquals(OffsetDateTime.of(2026, 6, 1, 10, 10, 0, 0, ZoneOffset.ofHours(8)), cronNext);

        OffsetDateTime rateNext = calculator.computeNext("FIX_RATE", "45", base);
        assertEquals(base.plusSeconds(45), rateNext);

        OffsetDateTime futureOnce = calculator.computeNext("ONCE", "2026-06-01 11:00:00", base);
        assertEquals(OffsetDateTime.of(2026, 6, 1, 11, 0, 0, 0, ZoneOffset.ofHours(8)), futureOnce);

        OffsetDateTime pastOnce = calculator.computeNext("ONCE", "2026-06-01 09:00:00", base);
        assertNull(pastOnce);

        assertNotNull(calculator.computeNext("FIX_RATE", "10", null));
    }

    @Test
    void previewNextTimes_clampsCountAndStopsWhenOnceExhausted() {
        List<OffsetDateTime> capped = calculator.previewNextTimes("FIX_RATE", "60", 50);
        assertEquals(20, capped.size());
        assertTrue(capped.get(1).isAfter(capped.get(0)));

        List<OffsetDateTime> minOne = calculator.previewNextTimes("FIX_RATE", "60", 0);
        assertEquals(1, minOne.size());

        List<OffsetDateTime> onceFuture = calculator.previewNextTimes("ONCE", "2099-12-31 23:59:59", 5);
        assertEquals(1, onceFuture.size());

        List<OffsetDateTime> oncePast = calculator.previewNextTimes("ONCE", "2020-01-01 00:00:00", 5);
        assertTrue(oncePast.isEmpty());
    }

    @Test
    void rejectsImpossibleLocalDate() {
        assertThrows(BusinessException.class, () -> calculator.validate("ONCE", "2030-02-30 12:00:00"));
    }

    @Test
    void rejectsOverflowingIntervalBeforeScheduling() {
        assertThrows(BusinessException.class, () -> calculator.validate("FIX_RATE", Long.toString(Long.MAX_VALUE)));
    }

    @Test
    void preservesLongIntervalsWithinDatabaseRange() {
        OffsetDateTime base = OffsetDateTime.parse("2030-01-01T00:00:00Z");
        assertEquals(base.plusSeconds(2147483648L), calculator.computeNext("FIX_RATE", "2147483648", base));
    }

    /** 数据库按绝对时间存储，跨年偏移和极端年份都应在入库前校验。 */
    @Test
    void rejectsUnstorableOnceTimeAfterOffsetConversion() {
        assertThrows(BusinessException.class, () -> calculator.validate("ONCE", "+294277-01-01T00:00:00Z"));
        assertThrows(BusinessException.class, () -> calculator.validate("ONCE", "+294276-12-31T23:30:00-01:00"));
        assertThrows(BusinessException.class, () -> calculator.validate("ONCE", "+999999999-12-31T23:30:00-01:00"));
        assertThrows(BusinessException.class, () -> calculator.validate("ONCE", "+294276-12-31T23:59:59.999999999Z"));
        calculator.validate("ONCE", "+294276-12-31T23:59:59.999999Z");
        calculator.validate("ONCE", "+294277-01-01T00:30:00+01:00");
    }
}
