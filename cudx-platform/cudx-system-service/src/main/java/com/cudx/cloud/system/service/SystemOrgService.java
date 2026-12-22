package com.cudx.cloud.system.service;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 组织机构树管理服务接口。
 */
public interface SystemOrgService {

    /**
     * 组织机构树节点视图对象。
     *
     * @param id            机构主键 ID
     * @param orgCode       机构编码
     * @param orgName       机构名称
     * @param parentId      直接上级机构 ID
     * @param parentIds     祖先机构 ID 路径（逗号分隔）
     * @param ancestorNames 祖先机构名称链路（斜杠分隔）
     * @param leaderId      负责人用户 ID
     * @param leaderName    负责人展示名称
     * @param phone         联系电话
     * @param email         联系邮箱
     * @param sortOrder     同级排序号
     * @param status        机构状态（ACTIVE/DISABLED）
     * @param remark        备注说明
     * @param createdAt     创建时间
     * @param children      下级子机构节点列表
     */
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

    /**
     * 新增或更新组织机构的命令参数。
     *
     * @param orgCode   机构编码
     * @param orgName   机构名称
     * @param parentId  直接上级机构 ID
     * @param leaderId  负责人用户 ID
     * @param phone     联系电话
     * @param email     联系邮箱
     * @param sortOrder 同级排序号
     * @param status    机构状态（ACTIVE/DISABLED）
     * @param remark    备注说明
     */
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

    /**
     * 按关键字和状态查询组织机构树，命中节点时自动保留祖先路径。
     *
     * @param keyword 机构名称、编码或负责人模糊查询关键字
     * @param status  机构状态筛选条件
     * @return 组织机构树列表
     */
    List<OrgTreeNode> listOrgTree(String keyword, String status);

    /**
     * 新增组织机构节点并自动生成祖先路径。
     *
     * @param cmd 保存组织机构命令
     * @return 新创建的组织机构节点
     */
    OrgTreeNode createOrg(SaveOrgCommand cmd);

    /**
     * 更新组织机构信息，上级变更时校验防环并级联更新子孙节点路径。
     *
     * @param id  组织机构 ID
     * @param cmd 保存组织机构命令
     * @return 更新后的组织机构节点
     */
    OrgTreeNode updateOrg(UUID id, SaveOrgCommand cmd);

    /**
     * 级联删除指定组织机构及其全部下级子机构。
     *
     * @param id 组织机构 ID
     */
    void deleteOrg(UUID id);

    /**
     * 利用 {@code sys_org.parent_ids} 祖先路径查询指定组织及所有子孙组织 ID 列表。
     *
     * @param tenantId  租户 ID
     * @param rootOrgId 根组织 ID
     * @return 包含自身及全部子孙组织的 ID 列表
     */
    List<UUID> resolveOrgSubtreeIds(String tenantId, UUID rootOrgId);
}
