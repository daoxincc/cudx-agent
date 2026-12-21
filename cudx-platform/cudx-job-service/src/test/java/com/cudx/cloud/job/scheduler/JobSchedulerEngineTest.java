package com.cudx.cloud.job.scheduler;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link JobSchedulerEngine} 自适应休眠间隔计算单元测试。
 */
class JobSchedulerEngineTest {

    @Test
    void shouldUseMinDelayWhenJobsClaimed() {
        assertEquals(1000L, JobSchedulerEngine.computeNextScanDelayMs(true, 120L, 5, 15));
    }

    @Test
    void shouldSleepMaxIdleWhenNoRunningJobs() {
        assertEquals(15000L, JobSchedulerEngine.computeNextScanDelayMs(false, null, 5, 15));
    }

    @Test
    void shouldCapSleepAtMaxIdleSeconds() {
        assertEquals(15000L, JobSchedulerEngine.computeNextScanDelayMs(false, 600L, 5, 15));
    }

    @Test
    void shouldWakeBeforePreReadWindow() {
        assertEquals(7000L, JobSchedulerEngine.computeNextScanDelayMs(false, 12L, 5, 15));
    }

    @Test
    void shouldFallbackToMinDelayWhenInsidePreReadWindow() {
        assertEquals(1000L, JobSchedulerEngine.computeNextScanDelayMs(false, 4L, 5, 15));
        assertEquals(1000L, JobSchedulerEngine.computeNextScanDelayMs(false, -3L, 5, 15));
    }
}
