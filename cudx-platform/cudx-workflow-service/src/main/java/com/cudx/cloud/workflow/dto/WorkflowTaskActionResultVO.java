package com.cudx.cloud.workflow.dto;

import com.cudx.cloud.workflow.entity.WfInstanceEntity;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 人工审批任务办理（同意/退回）结果视图对象。
 * <p>
 * 仅返回流程实例标识与推进后的必要运行状态，不包含表单数据与内部运行上下文变量，防止隐藏字段泄露。
 *
 * @param id             流程实例主键 ID
 * @param status         办理推进后的流程实例状态
 * @param currentNodeIds 当前活跃节点 ID 列表 JSON
 * @param finishedAt     流程结束时间（未结束时为 {@code null}）
 * @param updatedAt      最后更新时间
 */
public record WorkflowTaskActionResultVO(
        UUID id,
        String status,
        String currentNodeIds,
        OffsetDateTime finishedAt,
        OffsetDateTime updatedAt
) {

    /**
     * 基于推进后的流程实例实体构建最小化的任务办理结果视图对象。
     *
     * @param entity 推进后的流程实例实体
     * @return 任务办理结果视图对象
     */
    public static WorkflowTaskActionResultVO from(WfInstanceEntity entity) {
        if (entity == null) {
            return null;
        }
        return new WorkflowTaskActionResultVO(
                entity.getId(),
                entity.getStatus(),
                entity.getCurrentNodeIds(),
                entity.getFinishedAt(),
                entity.getUpdatedAt()
        );
    }
}
