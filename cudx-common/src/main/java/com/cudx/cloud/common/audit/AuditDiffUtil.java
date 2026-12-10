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

    private AuditDiffUtil() {}

    public record FieldDiff(
            String field,
            String changeType,
            Object beforeValue,
            Object afterValue
    ) {}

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
                diffs.add(new FieldDiff(key, "ADDED", null, newVal));
            } else if (inBefore && !inAfter && oldVal != null) {
                diffs.add(new FieldDiff(key, "REMOVED", oldVal, null));
            } else if (!Objects.equals(oldVal, newVal)) {
                diffs.add(new FieldDiff(key, "MODIFIED", oldVal, newVal));
            }
        }
        return diffs;
    }
}
