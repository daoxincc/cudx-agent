package com.cudx.cloud.workflow.service;

import com.cudx.cloud.api.workflow.ai.WorkflowAiNodeContractDTO;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.workflow.dto.PublishDefinitionRequest;
import com.cudx.cloud.workflow.dto.SaveDefinitionRequest;
import com.cudx.cloud.workflow.dto.SaveGraphRequest;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.entity.WfDefinitionEntity;

import java.util.List;
import java.util.UUID;

/**
 * 流程定义与版本发布服务接口。
 */
public interface WorkflowDefinitionService {

    /**
     * 分页查询流程定义列表。
     *
     * @param tenantId 租户 ID
     * @param query    分页与筛选条件
     * @return 分页结果
     */
    PageResult<WfDefinitionEntity> pageDefinitions(String tenantId, WorkflowPageQuery query);

    /**
     * 查询当前租户下全部已发布的可用流程定义（供发起流程页展示）。
     *
     * @param tenantId 租户 ID
     * @return 已发布流程列表
     */
    List<WfDefinitionEntity> listPublished(String tenantId);

    /**
     * 获取单个流程定义详情。
     *
     * @param tenantId 租户 ID
     * @param id       流程定义 ID
     * @return 流程定义实体
     */
    WfDefinitionEntity getById(String tenantId, UUID id);

    /**
     * 新增流程定义（自动初始化包含开始/结束节点的默认画布）。
     *
     * @param user 当前用户上下文
     * @param req  新增请求
     * @return 新建的流程定义
     */
    WfDefinitionEntity create(UserContext user, SaveDefinitionRequest req);

    /**
     * 更新流程定义基本信息。
     *
     * @param user 当前用户上下文
     * @param id   流程定义 ID
     * @param req  更新请求
     * @return 更新后的流程定义
     */
    WfDefinitionEntity update(UserContext user, UUID id, SaveDefinitionRequest req);

    /**
     * 保存流程画布与动态表单草稿。
     *
     * @param user 当前用户上下文
     * @param id   流程定义 ID
     * @param req  画布与表单 JSON
     * @return 更新后的流程定义
     */
    WfDefinitionEntity saveGraph(UserContext user, UUID id, SaveGraphRequest req);

    /**
     * 发布流程新版本（生成不可变版本快照供实例运行）。
     *
     * @param user 当前用户上下文
     * @param id   流程定义 ID
     * @return 发布后的流程定义
     */
    default WfDefinitionEntity publish(UserContext user, UUID id) {
        return publish(user, id, null);
    }

    /**
     * 发布流程新版本（支持携带草稿修订戳进行乐观锁校验，防止发布他人并发保存的草稿）。
     *
     * @param user 当前用户上下文
     * @param id   流程定义 ID
     * @param req  发布请求（可为 null）
     * @return 发布后的流程定义
     */
    WfDefinitionEntity publish(UserContext user, UUID id, PublishDefinitionRequest req);

    /**
     * 切换流程启停状态（PUBLISHED / DISABLED）。
     *
     * @param user   当前用户上下文
     * @param id     流程定义 ID
     * @param status 目标状态
     * @return 更新后的流程定义
     */
    WfDefinitionEntity toggleStatus(UserContext user, UUID id, String status);

    /**
     * 逻辑删除流程定义。
     *
     * @param user 当前用户上下文
     * @param id   流程定义 ID
     */
    void delete(UserContext user, UUID id);

    /**
     * 查询指定工作流发布版本中全部 AI 节点的生产执行与输出契约。
     *
     * @param definitionId 流程定义 ID
     * @param version      已发布的流程版本号
     * @param tenantId     租户 ID
     * @return 该版本内 AI 节点契约列表
     */
    List<WorkflowAiNodeContractDTO> listAiNodeContracts(UUID definitionId, Integer version, String tenantId);
}
