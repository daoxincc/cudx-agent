package com.cudx.cloud.admin.service;

import com.cudx.cloud.api.admin.dto.PromptRenderRequest;
import com.cudx.cloud.api.admin.dto.PromptRenderResult;
import com.cudx.cloud.api.admin.dto.PromptRuntimeConfig;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Prompt 工坊与不可变版本治理服务接口。
 */
public interface PromptService {

    /**
     * 创建或编辑 Prompt 模板命令参数。
     *
     * @param code        模板编码（租户内唯一）
     * @param name        模板名称
     * @param category    业务分类
     * @param description 模板描述
     */
    record SaveTemplateCommand(String code, String name, String category, String description) {}

    /**
     * 创建 Prompt 新版本命令参数。
     *
     * @param systemPrompt       系统提示词内容
     * @param userPromptTemplate 用户提示词模板
     * @param modelParams        推荐模型参数映射
     * @param changeLog          版本变更说明
     * @param publishImmediately 是否创建后立即发布
     */
    record CreateVersionCommand(
            String systemPrompt,
            String userPromptTemplate,
            Map<String, Object> modelParams,
            String changeLog,
            boolean publishImmediately
    ) {}

    /**
     * 查询当前租户下的全部 Prompt 模板列表（附带当前已发布版本号）。
     *
     * @param keyword 可选关键字（按名称/编码模糊搜索）
     * @return 模板视图列表
     */
    List<Map<String, Object>> listTemplates(String keyword);

    /**
     * 创建 Prompt 模板（自动初始化 v1 版本）。
     *
     * @param cmd 模板创建命令
     * @return 新建模板 ID
     */
    UUID createTemplate(SaveTemplateCommand cmd);

    /**
     * 编辑 Prompt 模板基础信息。
     *
     * @param templateId 模板 ID
     * @param cmd        编辑命令
     */
    void updateTemplate(UUID templateId, SaveTemplateCommand cmd);

    /**
     * 删除 Prompt 模板及其全部历史版本。
     *
     * @param templateId 模板 ID
     */
    void deleteTemplate(UUID templateId);

    /**
     * 查询指定 Prompt 模板的全部版本历史（按版本号倒序）。
     *
     * @param templateId 模板 ID
     * @return 版本列表
     */
    List<Map<String, Object>> listVersions(UUID templateId);

    /**
     * 为指定 Prompt 模板创建新的不可变版本。
     *
     * @param templateId 模板 ID
     * @param cmd        新版本命令
     * @return 新建版本 ID
     */
    UUID createVersion(UUID templateId, CreateVersionCommand cmd);

    /**
     * 将指定版本设为该模板的当前已发布版本（支持发布新版本或回滚历史版本）。
     *
     * @param templateId 模板 ID
     * @param versionId  目标版本 ID
     */
    void publishVersion(UUID templateId, UUID versionId);

    /**
     * 在线变量渲染预览：提取模板变量并用传入参数渲染结果。
     *
     * @param systemPrompt       系统提示词
     * @param userPromptTemplate 用户提示词模板
     * @param variables          变量键值对
     * @return 包含变量名列表与渲染结果的映射
     */
    Map<String, Object> renderPreview(String systemPrompt, String userPromptTemplate, Map<String, String> variables);

    /**
     * 内部接口：按租户与模板编码查询当前线上已发布版本运行期配置。
     *
     * @param code     模板编码
     * @param tenantId 租户标识
     * @return Prompt 运行期配置快照
     */
    PromptRuntimeConfig getPublishedByCode(String code, String tenantId);

    /**
     * 内部接口：按租户与不可变版本 ID 查询指定 Prompt 版本运行期配置。
     *
     * @param versionId 版本 ID
     * @param tenantId  租户标识
     * @return Prompt 运行期配置快照
     */
    PromptRuntimeConfig getByVersionId(UUID versionId, String tenantId);

    /**
     * 内部接口：按模板编码或版本 ID 执行服务端变量渲染。
     *
     * @param request 渲染请求
     * @return 渲染后的提示词与推荐推理参数
     */
    PromptRenderResult render(PromptRenderRequest request);
}
