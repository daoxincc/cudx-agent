package com.cudx.cloud.common.mybatis.handler;

import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import org.apache.ibatis.reflection.MetaObject;

import java.time.OffsetDateTime;

/**
 * CUDX 统一 MyBatis-Plus 通用审计字段自动填充处理器。
 * <p>
 * 负责在实体标注 {@code @TableField(fill = ...)} 时自动填充以下标准审计列：
 * <ul>
 *   <li>{@code createdAt}（{@code INSERT}）：为 {@code null} 时自动填充当前 {@link OffsetDateTime}；</li>
 *   <li>{@code updatedAt}（{@code INSERT_UPDATE}）：插入为 {@code null} 时填充，更新时强制刷新为当前时间；</li>
 *   <li>{@code createdBy}（{@code INSERT}）：为 {@code null} 时从 {@link UserContextHolder} 取当前 {@code userId}，无上下文兜底 {@code "system"}；</li>
 *   <li>{@code updatedBy}（{@code INSERT_UPDATE}）：插入为 {@code null} 时填充，更新时若存在登录用户则刷新为当前 {@code userId}，无上下文仅在原值为空时兜底 {@code "system"}。</li>
 * </ul>
 * <b>注意</b>：MyBatis-Plus 仅对携带实体的 {@code insert(entity)} / {@code updateById(entity)} / {@code update(entity, wrapper)}
 * 触发自动填充；无实体的 {@code mapper.update(LambdaUpdateWrapper)} 仍需显式 {@code .set(Entity::getUpdatedAt, OffsetDateTime.now())}。
 */
public class CudxAuditMetaObjectHandler implements MetaObjectHandler {

    /** 无登录上下文（系统初始化、定时任务、异步回调等）时的默认操作人标识 */
    public static final String SYSTEM_OPERATOR = "system";

    private static final String FIELD_CREATED_AT = "createdAt";
    private static final String FIELD_UPDATED_AT = "updatedAt";
    private static final String FIELD_CREATED_BY = "createdBy";
    private static final String FIELD_UPDATED_BY = "updatedBy";

    @Override
    public void insertFill(MetaObject metaObject) {
        OffsetDateTime now = OffsetDateTime.now();
        String operator = resolveCurrentOperator();
        fillIfNull(metaObject, FIELD_CREATED_AT, OffsetDateTime.class, now);
        fillIfNull(metaObject, FIELD_UPDATED_AT, OffsetDateTime.class, now);
        fillIfNull(metaObject, FIELD_CREATED_BY, String.class, operator);
        fillIfNull(metaObject, FIELD_UPDATED_BY, String.class, operator);
    }

    /**
     * 仅当目标字段存在匹配类型的 setter 且当前值为空或空白字符串时才执行自动填充。
     *
     * @param metaObject   MyBatis 实体元对象
     * @param fieldName    实体字段名
     * @param expectedType 期望字段类型
     * @param value        待填充值
     */
    private void fillIfNull(MetaObject metaObject, String fieldName, Class<?> expectedType, Object value) {
        if (!hasTypedSetter(metaObject, fieldName, expectedType)) {
            return;
        }
        Object existing = this.getFieldValByName(fieldName, metaObject);
        if (existing == null || (existing instanceof String s && s.isBlank())) {
            this.setFieldValByName(fieldName, value, metaObject);
        }
    }

    @Override
    public void updateFill(MetaObject metaObject) {
        // 更新时强制刷新 updatedAt，确保并发覆盖审计时间戳准确
        if (hasTypedSetter(metaObject, FIELD_UPDATED_AT, OffsetDateTime.class)) {
            this.setFieldValByName(FIELD_UPDATED_AT, OffsetDateTime.now(), metaObject);
        }
        if (hasTypedSetter(metaObject, FIELD_UPDATED_BY, String.class)) {
            String currentUserId = resolveAuthenticatedUserId();
            if (currentUserId != null) {
                this.setFieldValByName(FIELD_UPDATED_BY, currentUserId, metaObject);
            } else {
                // 无登录上下文（定时任务/系统回调）时仅在原值为空时兜底 system，避免覆盖业务显式指定的操作人
                Object existing = this.getFieldValByName(FIELD_UPDATED_BY, metaObject);
                if (existing == null || existing.toString().isBlank()) {
                    this.setFieldValByName(FIELD_UPDATED_BY, SYSTEM_OPERATOR, metaObject);
                }
            }
        }
    }

    /**
     * 检查元对象是否存在指定字段且其 setter 参数类型兼容期望类型。
     *
     * @param metaObject   MyBatis 实体元对象
     * @param fieldName    字段名
     * @param expectedType 期望类型
     * @return 具备兼容 setter 返回 {@code true}
     */
    private boolean hasTypedSetter(MetaObject metaObject, String fieldName, Class<?> expectedType) {
        return metaObject.hasSetter(fieldName)
                && expectedType.isAssignableFrom(metaObject.getSetterType(fieldName));
    }

    /**
     * 解析当前操作人标识（存在登录用户返回其 userId，否则回退 {@link #SYSTEM_OPERATOR}）。
     *
     * @return 当前操作人标识
     */
    private String resolveCurrentOperator() {
        String userId = resolveAuthenticatedUserId();
        return userId != null ? userId : SYSTEM_OPERATOR;
    }

    /**
     * 从当前线程 {@link UserContextHolder} 提取已认证用户 ID。
     *
     * @return 去空白后的用户 ID，无登录上下文时返回 {@code null}
     */
    private String resolveAuthenticatedUserId() {
        UserContext ctx = UserContextHolder.get();
        if (ctx != null && ctx.userId() != null && !ctx.userId().isBlank()) {
            return ctx.userId().trim();
        }
        return null;
    }
}
