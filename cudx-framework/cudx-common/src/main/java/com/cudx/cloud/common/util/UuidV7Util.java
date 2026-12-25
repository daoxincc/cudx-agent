package com.cudx.cloud.common.util;

import java.security.SecureRandom;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

/**
 * RFC 9562 标准时间有序 UUIDv7 生成工具（零第三方依赖，虚拟线程友好且同毫秒严格单调递增）。
 * <p>
 * 位布局（128 bit）：
 * <ul>
 *   <li>48 bit：Unix 毫秒时间戳（大端序，保证按时间字典序与 B-Tree 顺序追加）</li>
 *   <li>4 bit：版本号 {@code 0111}（7）</li>
 *   <li>12 bit：同毫秒单调递增序列号（{@code rand_a}，防止高并发同毫秒乱序）</li>
 *   <li>2 bit：RFC 9562 变体标识 {@code 10}</li>
 *   <li>62 bit：密码学安全随机数（{@code rand_b}）</li>
 * </ul>
 */
public final class UuidV7Util {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ReentrantLock LOCK = new ReentrantLock();
    private static final int MAX_SEQUENCE = 0x0FFF;

    private static long lastTimestampMs = -1L;
    private static int sequence = 0;

    /**
     * 私有构造方法，禁止外部实例化工具类。
     */
    private UuidV7Util() {
    }

    /**
     * 生成一个时间有序的 RFC 9562 UUIDv7 实例（使用 {@link ReentrantLock} 避免 Java 21 虚拟线程 pinning）。
     *
     * @return 时间有序 UUIDv7
     */
    public static UUID nextId() {
        long timestamp;
        int seq;
        LOCK.lock();
        try {
            long nowMs = System.currentTimeMillis();
            if (nowMs > lastTimestampMs) {
                lastTimestampMs = nowMs;
                // 新毫秒起始随机化低 10 位，既保留高熵又预留充足的同毫秒递增空间
                sequence = RANDOM.nextInt(0x0400);
            } else {
                sequence++;
                if (sequence > MAX_SEQUENCE) {
                    // 单毫秒超过 4096 次生成时向前推进 1 毫秒，确保严格单调递增
                    lastTimestampMs++;
                    sequence = 0;
                }
            }
            timestamp = lastTimestampMs;
            seq = sequence;
        } finally {
            LOCK.unlock();
        }

        long msb = ((timestamp & 0xFFFFFFFFFFFFL) << 16)
                | 0x7000L
                | (seq & 0x0FFFL);
        long lsb = (RANDOM.nextLong() & 0x3FFFFFFFFFFFFFFFL)
                | 0x8000000000000000L;
        return new UUID(msb, lsb);
    }

    /**
     * 生成时间有序 UUIDv7 的标准 36 位字符串表示。
     *
     * @return UUIDv7 字符串
     */
    public static String nextIdString() {
        return nextId().toString();
    }
}
