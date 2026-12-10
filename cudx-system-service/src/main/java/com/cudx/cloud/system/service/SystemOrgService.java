package com.cudx.cloud.system.service;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 组织机构树管理服务接口。
 */
public interface SystemOrgService {

    record OrgTreeNode(
            UUID id,
            String orgCode,
            String orgName,
            UUID parentId,
            String parentIds,
            String ancestorNames,
            UUID leaderId,
            String leaderName,
            String phone,
            String email,
            int sortOrder,
            String status,
            String remark,
            OffsetDateTime createdAt,
            List<OrgTreeNode> children
    ) {}

    record SaveOrgCommand(
            String orgCode,
            String orgName,
            UUID parentId,
            UUID leaderId,
            String phone,
            String email,
            Integer sortOrder,
            String status,
            String remark
    ) {}

    List<OrgTreeNode> listOrgTree(String keyword, String status);

    OrgTreeNode createOrg(SaveOrgCommand cmd);

    OrgTreeNode updateOrg(UUID id, SaveOrgCommand cmd);

    void deleteOrg(UUID id);
}
