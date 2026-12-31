package com.cudx.cloud.workflow.dto;

import com.cudx.cloud.workflow.entity.WfInstanceEntity;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 流程实例详情对外视图对象（按字段权限脱敏，排除内部运行上下文 {@code variables}、幂等摘要与冻结依赖等内部字段）。
 *
 * @param id             流程实例主键 ID
 * @param tenantId       所属租户 ID
 * @param orgId          所属组织机构 ID
 * @param definitionId   关联流程定义 ID
 * @param version        绑定流程定义版本号
 * @param flowCode       流程编码快照
 * @param flowName       流程名称快照
 * @param title          流程实例标题
 * @param bizKey         关联业务单据键
 * @param starterId      流程发起人用户 ID
 * @param starterName    流程发起人姓名快照
 * @param status         流程实例状态
 * @param currentNodeIds 当前活跃节点 ID 列表 JSON
 * @param formData       按当前查看者字段权限脱敏后的表单数据 JSON
 * @param errorMessage   流程异常错误信息
 * @param startedAt      流程发起时间
 * @param finishedAt     流程结束时间
 * @param updatedAt      最后更新时间
 */
public record WorkflowInstanceSummaryVO(
        UUID id,
        String tenantId,
        UUID orgId,
        UUID definitionId,
        Integer version,
        String flowCode,
        String flowName,
        String title,
        String bizKey,
        String starterId,
        String starterName,
        String status,
        String currentNodeIds,
        String formData,
        String errorMessage,
        OffsetDateTime startedAt,
        OffsetDateTime finishedAt,
        OffsetDateTime updatedAt
) {

    /**
     * 基于流程实例实体与脱敏后的表单数据构建对外实例摘要视图对象。
     *
     * @param entity         流程实例实体
     * @param maskedFormData 按字段权限脱敏后的表单数据 JSON
     * @return 不含内部运行变量的流程实例摘要视图对象
     */
    public static WorkflowInstanceSummaryVO from(WfInstanceEntity entity, String maskedFormData) {
        if (entity == null) {
            return null;
        }
        return new WorkflowInstanceSummaryVO(
                entity.getId(),
                entity.getTenantId(),
                entity.getOrgId(),
                entity.getDefinitionId(),
                entity.getVersion(),
                entity.getFlowCode(),
                entity.getFlowName(),
                entity.getTitle(),
                entity.getBizKey(),
                entity.getStarterId(),
                entity.getStarterName(),
                entity.getStatus(),
                entity.getCurrentNodeIds(),
                maskedFormData,
                entity.getErrorMessage(),
                entity.getStartedAt(),
                entity.getFinishedAt(),
                entity.getUpdatedAt()
        );
    }
}
