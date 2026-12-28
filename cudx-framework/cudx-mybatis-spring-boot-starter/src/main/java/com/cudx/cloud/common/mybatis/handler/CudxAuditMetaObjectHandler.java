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
        if (hasTypedSetter(metaObject, FIELD_UPDATED_AT, OffsetDateTime.class)) {
            this.setFieldValByName(FIELD_UPDATED_AT, OffsetDateTime.now(), metaObject);
        }
        if (hasTypedSetter(metaObject, FIELD_UPDATED_BY, String.class)) {
            String currentUserId = resolveAuthenticatedUserId();
            if (currentUserId != null) {
                this.setFieldValByName(FIELD_UPDATED_BY, currentUserId, metaObject);
            } else {
                Object existing = this.getFieldValByName(FIELD_UPDATED_BY, metaObject);
                if (existing == null || existing.toString().isBlank()) {
                    this.setFieldValByName(FIELD_UPDATED_BY, SYSTEM_OPERATOR, metaObject);
                }
            }
        }
    }

    private boolean hasTypedSetter(MetaObject metaObject, String fieldName, Class<?> expectedType) {
        return metaObject.hasSetter(fieldName)
                && expectedType.isAssignableFrom(metaObject.getSetterType(fieldName));
    }

    private String resolveCurrentOperator() {
        String userId = resolveAuthenticatedUserId();
        return userId != null ? userId : SYSTEM_OPERATOR;
    }

    private String resolveAuthenticatedUserId() {
        UserContext ctx = UserContextHolder.get();
        if (ctx != null && ctx.userId() != null && !ctx.userId().isBlank()) {
            return ctx.userId().trim();
        }
        return null;
    }
}
