package com.cudx.cloud.api.job.model;

/** 任务执行日志与告警的文本截断规则。 */
public final class JobLogText {

    /** 禁止实例化。 */
    private JobLogText() {
    }

    /**
     * 取不拆分 UTF-16 代理对的日志前缀，避免回调或通知序列化失败。
     *
     * @param text 日志内容
     * @param limit 非负长度上限
     * @return 不超过上限的文本前缀
     */
    public static String prefix(CharSequence text, int limit) {
        return text.subSequence(0, prefixLength(text, limit)).toString();
    }

    /**
     * 计算日志缓冲区可原地保留的长度。
     *
     * @param text 日志内容
     * @param limit 非负长度上限
     * @return 保留长度
     */
    static int prefixLength(CharSequence text, int limit) {
        int end = Math.min(limit, text.length());
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return end;
    }
}
