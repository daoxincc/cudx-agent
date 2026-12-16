package com.cudx.cloud.job.enums;

/**
 * 定时任务多实例路由策略枚举。
 */
public enum JobRouteStrategy {
    /** 轮询 */
    ROUND_ROBIN,
    /** 随机 */
    RANDOM,
    /** 固定第一个健康实例 */
    FIRST,
    /** 故障转移（依次尝试直至命中健康实例） */
    FAILOVER,
    /** 分片广播（向全部健康实例同时下发，并携带 shardIndex/shardTotal） */
    SHARDING_BROADCAST
}
