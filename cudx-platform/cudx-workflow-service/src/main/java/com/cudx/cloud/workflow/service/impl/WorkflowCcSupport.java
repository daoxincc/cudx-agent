package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.entity.WfCcRecordEntity;
import com.cudx.cloud.workflow.mapper.WfCcRecordMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 工作流抄送记录协作者：负责当前用户的抄送分页查询与已读状态维护。
 */
@Component
public class WorkflowCcSupport {

    private final WfCcRecordMapper ccRecordMapper;

    /**
     * 构造方法，注入抄送记录 Mapper。
     *
     * @param ccRecordMapper 抄送记录 Mapper
     */
    public WorkflowCcSupport(WfCcRecordMapper ccRecordMapper) {
        this.ccRecordMapper = ccRecordMapper;
    }

    /**
     * 分页查询当前用户的抄送记录（未读优先、按创建时间倒序）。
     *
     * @param user  当前登录用户上下文
     * @param query 分页与关键字查询参数
     * @return 抄送记录分页结果
     */
    public PageResult<WfCcRecordEntity> pageMyCc(UserContext user, WorkflowPageQuery query) {
        LambdaQueryWrapper<WfCcRecordEntity> wrapper = new LambdaQueryWrapper<WfCcRecordEntity>()
                .eq(WfCcRecordEntity::getTenantId, normalizeTenant(user.tenantId()))
                .eq(WfCcRecordEntity::getUserId, user.userId())
                .orderByAsc(WfCcRecordEntity::getRead)
                .orderByDesc(WfCcRecordEntity::getCreatedAt);
        if (query.keyword() != null && !query.keyword().isBlank()) {
            String kw = query.keyword().trim();
            wrapper.and(w -> w.like(WfCcRecordEntity::getInstanceTitle, kw)
                    .or()
                    .like(WfCcRecordEntity::getFlowName, kw));
        }
        Page<WfCcRecordEntity> page = ccRecordMapper.selectPage(
                new Page<>(query.safePageNum(), query.safePageSize()), wrapper);
        return PageResult.of(page.getRecords(), page.getTotal(), query.safePageNum(), query.safePageSize());
    }

    /**
     * 将当前用户的单条抄送记录标记为已读。
     *
     * @param user 当前登录用户上下文
     * @param ccId 抄送记录 ID
     */
    @Transactional(rollbackFor = Exception.class)
    public void markCcRead(UserContext user, UUID ccId) {
        ccRecordMapper.update(
                new LambdaUpdateWrapper<WfCcRecordEntity>()
                        .eq(WfCcRecordEntity::getTenantId, normalizeTenant(user.tenantId()))
                        .eq(WfCcRecordEntity::getUserId, user.userId())
                        .eq(WfCcRecordEntity::getId, ccId)
                        .set(WfCcRecordEntity::getRead, true)
                        .set(WfCcRecordEntity::getReadAt, OffsetDateTime.now())
        );
    }

    /**
     * 将当前用户的全部未读抄送记录一键标记为已读。
     *
     * @param user 当前登录用户上下文
     */
    @Transactional(rollbackFor = Exception.class)
    public void markAllCcRead(UserContext user) {
        ccRecordMapper.update(
                new LambdaUpdateWrapper<WfCcRecordEntity>()
                        .eq(WfCcRecordEntity::getTenantId, normalizeTenant(user.tenantId()))
                        .eq(WfCcRecordEntity::getUserId, user.userId())
                        .eq(WfCcRecordEntity::getRead, false)
                        .set(WfCcRecordEntity::getRead, true)
                        .set(WfCcRecordEntity::getReadAt, OffsetDateTime.now())
        );
    }

    /**
     * 判断指定用户是否为该流程实例的抄送接收人。
     *
     * @param tenantId   租户 ID
     * @param instanceId 流程实例 ID
     * @param userId     用户 ID
     * @return 存在抄送记录返回 {@code true}
     */
    public boolean hasCcRecord(String tenantId, UUID instanceId, String userId) {
        if (instanceId == null || userId == null || userId.isBlank()) {
            return false;
        }
        Long count = ccRecordMapper.selectCount(
                new LambdaQueryWrapper<WfCcRecordEntity>()
                        .eq(WfCcRecordEntity::getTenantId, normalizeTenant(tenantId))
                        .eq(WfCcRecordEntity::getInstanceId, instanceId)
                        .eq(WfCcRecordEntity::getUserId, userId)
        );
        return count != null && count > 0;
    }

    /**
     * 规范化租户标识，为空时回退至默认租户。
     *
     * @param tenantId 原始租户 ID
     * @return 规范化后的租户 ID
     */
    private String normalizeTenant(String tenantId) {
        return (tenantId == null || tenantId.isBlank()) ? TenantConstants.DEFAULT_TENANT : tenantId;
    }
}
