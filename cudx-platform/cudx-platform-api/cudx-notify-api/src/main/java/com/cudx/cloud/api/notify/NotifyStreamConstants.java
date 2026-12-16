package com.cudx.cloud.api.notify;

/**
 * 通知中心 Redis Stream 与实时推送频道常量定义。
 */
public final class NotifyStreamConstants {

    /**
     * 异步通知投递 Redis Stream Key。
     */
    public static final String STREAM_KEY = "cudx:notify:stream";

    /**
     * 通知中心消费组名称。
     */
    public static final String CONSUMER_GROUP = "cudx-notify-group";

    /**
     * 跨实例实时 SSE 推送广播的 Redis Pub/Sub 频道。
     */
    public static final String PUSH_TOPIC = "cudx:notify:push";

    /**
     * Stream 消息体 JSON 字段名。
     */
    public static final String PAYLOAD_FIELD = "payload";

    /**
     * 私有构造方法，防止工具常量类被实例化。
     */
    private NotifyStreamConstants() {
    }
}
