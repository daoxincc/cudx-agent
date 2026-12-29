package com.cudx.cloud.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.workflow.entity.WfBizDocumentStatusEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 试点业务单据状态回写表 Mapper（Wave 1 G2）。
 */
@Mapper
public interface WfBizDocumentStatusMapper extends BaseMapper<WfBizDocumentStatusEntity> {

    /**
     * 原子 UPSERT 业务单据状态记录（按 {@code (tenant_id, biz_object_type, biz_object_id)} 唯一键幂等更新）。
     *
     * @param entity 业务单据状态实体
     * @return 受影响行数
     */
    @Insert("""
            INSERT INTO workflow_center.wf_biz_document_status (
                id, tenant_id, org_id, biz_object_type, biz_object_id, biz_object_version,
                business_status, last_instance_id, last_action_id, last_action_code,
                last_external_receipt_id, payload_snapshot, created_at, updated_at
            ) VALUES (
                #{e.id}, #{e.tenantId}, #{e.orgId}, #{e.bizObjectType}, #{e.bizObjectId}, #{e.bizObjectVersion},
                #{e.businessStatus}, #{e.lastInstanceId}, #{e.lastActionId}, #{e.lastActionCode},
                #{e.lastExternalReceiptId}, CAST(#{e.payloadSnapshot} AS jsonb), #{e.createdAt}, #{e.updatedAt}
            )
            ON CONFLICT (tenant_id, biz_object_type, biz_object_id) DO UPDATE SET
                biz_object_version       = EXCLUDED.biz_object_version,
                business_status          = EXCLUDED.business_status,
                last_instance_id         = EXCLUDED.last_instance_id,
                last_action_id           = EXCLUDED.last_action_id,
                last_action_code         = EXCLUDED.last_action_code,
                last_external_receipt_id = EXCLUDED.last_external_receipt_id,
                payload_snapshot         = EXCLUDED.payload_snapshot,
                updated_at               = EXCLUDED.updated_at
            """)
    int upsertDocumentStatus(@Param("e") WfBizDocumentStatusEntity entity);
}
