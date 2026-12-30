package com.cudx.cloud.common.audit;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 审计数据快照字段级 Diff 计算器。
 */
public final class AuditDiffUtil {

    /** 私有构造器，禁止外部实例化 */
    private AuditDiffUtil() {}

    /**
     * 单个字段的变更差异描述。
     *
     * @param field       字段名
     * @param changeType  变更类型（ADDED / REMOVED / MODIFIED）
     * @param beforeValue 变更前的值
     * @param afterValue  变更后的值
     */
    public record FieldDiff(
            String field,
            String changeType,
            Object beforeValue,
            Object afterValue
    ) {}

    /**
     * 计算变更前后两个数据快照 Map 的字段级差异列表。
     *
     * @param before 变更前快照
     * @param after  变更后快照
     * @return 字段变更差异列表
     */
    public static List<FieldDiff> diff(Map<String, Object> before, Map<String, Object> after) {
        Set<String> keys = new LinkedHashSet<>();
        if (before != null) {
            keys.addAll(before.keySet());
        }
        if (after != null) {
            keys.addAll(after.keySet());
        }

        List<FieldDiff> diffs = new ArrayList<>();
        for (String key : keys) {
            boolean inBefore = before != null && before.containsKey(key);
            boolean inAfter = after != null && after.containsKey(key);
            Object oldVal = inBefore ? before.get(key) : null;
            Object newVal = inAfter ? after.get(key) : null;

            if (!inBefore && inAfter && newVal != null) {
                diffs.add(new FieldDiff(key, AuditDiffChangeType.ADDED.name(), null, newVal));
            } else if (inBefore && !inAfter && oldVal != null) {
                diffs.add(new FieldDiff(key, AuditDiffChangeType.REMOVED.name(), oldVal, null));
            } else if (!Objects.equals(oldVal, newVal)) {
                diffs.add(new FieldDiff(key, AuditDiffChangeType.MODIFIED.name(), oldVal, newVal));
            }
        }
        return diffs;
    }
}
