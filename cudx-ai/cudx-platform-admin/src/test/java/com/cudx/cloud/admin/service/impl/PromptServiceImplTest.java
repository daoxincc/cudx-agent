package com.cudx.cloud.admin.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.admin.entity.PromptTemplateEntity;
import com.cudx.cloud.admin.entity.PromptVersionEntity;
import com.cudx.cloud.admin.enums.PlatformAdminErrorCode;
import com.cudx.cloud.admin.mapper.PromptTemplateMapper;
import com.cudx.cloud.admin.mapper.PromptVersionMapper;
import com.cudx.cloud.admin.service.PromptService;
import com.cudx.cloud.api.admin.dto.PromptRenderRequest;
import com.cudx.cloud.api.admin.dto.PromptRenderResult;
import com.cudx.cloud.api.admin.dto.PromptRuntimeConfig;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.ObjectTypeHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link PromptServiceImpl} Prompt 工坊与不可变版本治理单元测试。
 */
@ExtendWith(MockitoExtension.class)
class PromptServiceImplTest {

    @Mock
    private PromptTemplateMapper templateMapper;
    @Mock
    private PromptVersionMapper versionMapper;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private PromptServiceImpl service;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), PromptTemplateEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), PromptVersionEntity.class);
    }

    @BeforeEach
    void setUp() {
        service = new PromptServiceImpl(templateMapper, versionMapper, objectMapper);
        UserContextHolder.set(new UserContext(
                "u-1", "admin", "tenant-a", Set.of("ADMIN"), Set.of("*"),
                true, UUID.randomUUID().toString(), "ORG1", DataScopeType.ALL, Set.of()));
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("模板列表、创建（含初始化 v1）、编辑与删除应正常执行并校验编码唯一性")
    void templateLifecycle() {
        UUID tplId = UUID.randomUUID();
        UUID verId = UUID.randomUUID();
        PromptTemplateEntity tpl = buildTemplate(tplId, "qa_bot", verId);
        PromptVersionEntity ver = buildVersion(verId, tplId, 1, "你是{{role}}", "问题：{{question}}");
        ver.setVariablesSchema("[\"role\",\"question\"]");
        ver.setModelParams("{\"temperature\":0.2}");

        when(templateMapper.selectList(any())).thenReturn(List.of(tpl));
        when(versionMapper.selectOne(any())).thenReturn(ver);
        when(versionMapper.selectCount(any())).thenReturn(2L);

        List<Map<String, Object>> list = service.listTemplates("qa");
        assertEquals(1, list.size());
        assertEquals(1, list.getFirst().get("publishedVersionNo"));
        assertEquals(2L, list.getFirst().get("versionCount"));

        // 校验必填与重名
        assertThrows(BusinessException.class, () -> service.createTemplate(new PromptService.SaveTemplateCommand("", "n", null, null)));
        when(templateMapper.selectCount(any())).thenReturn(1L);
        assertThrows(BusinessException.class, () -> service.createTemplate(new PromptService.SaveTemplateCommand("qa_bot", "QA", "CHAT", "desc")));

        // 正常创建
        when(templateMapper.selectCount(any())).thenReturn(0L);
        UUID createdId = service.createTemplate(new PromptService.SaveTemplateCommand("new_code", "新模板", "agent", "描述"));
        assertNotNull(createdId);
        verify(templateMapper).insert(any(PromptTemplateEntity.class));
        verify(versionMapper).insert(any(PromptVersionEntity.class));

        // 编辑与删除
        when(templateMapper.selectOne(any())).thenReturn(tpl);
        service.updateTemplate(tplId, new PromptService.SaveTemplateCommand("qa_bot", "QA v2", null, "updated"));
        // 初始化发布指针和编辑基础信息均采用局部更新。
        verify(templateMapper, times(2)).update(any());

        service.deleteTemplate(tplId);
        verify(versionMapper).delete(any());
        verify(templateMapper).delete(any());
    }

    @Test
    @DisplayName("版本列表、新建不可变版本（立即发布）与发布回滚应正确更新发布指针")
    void versionManagementAndPublish() {
        UUID tplId = UUID.randomUUID();
        UUID v1Id = UUID.randomUUID();
        PromptTemplateEntity tpl = buildTemplate(tplId, "qa_bot", v1Id);
        PromptVersionEntity v1 = buildVersion(v1Id, tplId, 1, "sys {{a}}", "usr {{b}}");

        when(templateMapper.selectOne(any())).thenReturn(tpl);
        when(versionMapper.selectList(any())).thenReturn(List.of(v1));

        List<Map<String, Object>> versions = service.listVersions(tplId);
        assertEquals(1, versions.size());
        assertEquals(true, versions.getFirst().get("isPublished"));

        UUID v2Id = service.createVersion(tplId, new PromptService.CreateVersionCommand(
                "sys {{x}}", "usr {{y}}", Map.of("top_p", 0.9), "新增变量", true));
        assertNotNull(v2Id);
        verify(versionMapper).insert(any(PromptVersionEntity.class));
        verify(templateMapper).update(any());

        // 发布不存在版本抛 404，存在版本正常更新
        when(versionMapper.selectOne(any())).thenReturn(null);
        assertThrows(BusinessException.class, () -> service.publishVersion(tplId, UUID.randomUUID()));

        when(versionMapper.selectOne(any())).thenReturn(v1);
        service.publishVersion(tplId, v1Id);
        verify(versionMapper).update(any());
    }

    @Test
    @DisplayName("在线渲染预览及内部按编码/版本渲染应提取变量、替换占位符并报告缺失变量")
    void renderPreviewAndInternalRuntimeRender() {
        Map<String, Object> preview = service.renderPreview(
                "你好 {{name}}", "订单 {{order_id}} 状态 {{status}}", Map.of("name", "Alice", "order_id", "1001"));
        assertEquals("你好 Alice", preview.get("renderedSystemPrompt"));
        assertEquals("订单 1001 状态 {{status}}", preview.get("renderedUserPrompt"));
        assertEquals(List.of("name", "order_id", "status"), preview.get("variables"));

        UUID tplId = UUID.randomUUID();
        UUID verId = UUID.randomUUID();
        PromptTemplateEntity tpl = buildTemplate(tplId, "order_tpl", verId);
        PromptVersionEntity ver = buildVersion(verId, tplId, 3, "你是{{role}}", "分析{{topic}}");
        ver.setVariablesSchema("[\"role\",\"topic\"]");
        ver.setModelParams("{\"temperature\":0.3}");

        when(templateMapper.selectOne(any())).thenReturn(tpl);
        when(versionMapper.selectOne(any())).thenReturn(ver);
        PromptRuntimeConfig cfgByCode = service.getPublishedByCode("order_tpl", "tenant-a");
        assertEquals(3, cfgByCode.versionNo());

        PromptRenderResult renderByCode = service.render(
                new PromptRenderRequest("tenant-a", "order_tpl", null, Map.of("role", "顾问")));
        assertEquals("你是顾问", renderByCode.renderedSystemPrompt());
        assertEquals("分析{{topic}}", renderByCode.renderedUserPrompt());
        assertEquals(List.of("topic"), renderByCode.missingVariables());

        PromptRenderResult renderByVer = service.render(
                new PromptRenderRequest("tenant-a", null, verId, Map.of("role", "专家", "topic", "财报")));
        assertEquals("你是专家", renderByVer.renderedSystemPrompt());
        assertEquals("分析财报", renderByVer.renderedUserPrompt());
        assertTrue(renderByVer.missingVariables().isEmpty());

        // 异常分支
        assertThrows(BusinessException.class, () -> service.render(null));
        assertThrows(BusinessException.class, () -> service.getPublishedByCode("", "tenant-a"));
        assertThrows(BusinessException.class, () -> service.getByVersionId(null, "tenant-a"));
        assertThrows(BusinessException.class, () -> service.getPublishedByCode("code", ""));

        UserContextHolder.clear();
        assertThrows(BusinessException.class, () -> service.listTemplates(null));
    }

    private PromptTemplateEntity buildTemplate(UUID id, String code, UUID publishedVersionId) {
        PromptTemplateEntity e = new PromptTemplateEntity();
        e.setId(id);
        e.setTenantId("tenant-a");
        e.setCode(code);
        e.setName(code);
        e.setCategory("GENERAL");
        e.setPublishedVersionId(publishedVersionId);
        e.setStatus("ACTIVE");
        e.setCreatedAt(OffsetDateTime.now());
        e.setUpdatedAt(OffsetDateTime.now());
        return e;
    }

    private PromptVersionEntity buildVersion(UUID id, UUID tplId, int no, String sys, String usr) {
        PromptVersionEntity v = new PromptVersionEntity();
        v.setId(id);
        v.setTenantId("tenant-a");
        v.setTemplateId(tplId);
        v.setVersionNo(no);
        v.setSystemPrompt(sys);
        v.setUserPromptTemplate(usr);
        v.setVariablesSchema("[]");
        v.setModelParams("{}");
        v.setCreatedAt(OffsetDateTime.now());
        return v;
    }

    /** 预览时空值与缺失变量一样保留原占位符，空字符串和特殊字符应按原值替换。 */
    @Test
    void previewPreservesNullPlaceholderAndLiteralValues() {
        Map<String, String> variables = new HashMap<>();
        variables.put("name", null);
        variables.put("empty", "");
        variables.put("path", "$1\\tmp");
        var preview = service.renderPreview("{{ name }}{{empty}}", "{{path}} {{unknown}}", variables);
        assertEquals("{{ name }}", preview.get("renderedSystemPrompt"));
        assertEquals("$1\\tmp {{unknown}}", preview.get("renderedUserPrompt"));
    }

    /** 无效查询参数应返回对应的业务错误。 */
    @Test
    void rejectsMissingRuntimeArguments() {
        assertEquals(PlatformAdminErrorCode.PROMPT_RENDER_REQUEST_REQUIRED.messageCode(),
                assertThrows(BusinessException.class, () -> service.render(null)).getMessageCode());
        assertEquals(PlatformAdminErrorCode.TENANT_ID_REQUIRED.messageCode(),
                assertThrows(BusinessException.class, () -> service.getPublishedByCode("app", null)).getMessageCode());
        assertEquals(PlatformAdminErrorCode.TENANT_ID_REQUIRED.messageCode(),
                assertThrows(BusinessException.class, () -> service.getByVersionId(null, " ")).getMessageCode());
        assertEquals(PlatformAdminErrorCode.PROMPT_VERSION_ID_REQUIRED.messageCode(),
                assertThrows(BusinessException.class, () -> service.getByVersionId(null, "t")).getMessageCode());
        for (String code : new String[]{null, " "}) {
            assertEquals(PlatformAdminErrorCode.PROMPT_CODE_REQUIRED.messageCode(),
                    assertThrows(BusinessException.class, () -> service.getPublishedByCode(code, "t")).getMessageCode());
        }
    }

    /** 区分未发布、找不到模板和找不到指定版本。 */
    @Test
    void reportsMissingPublicationPrecisely() {
        UUID id = UUID.randomUUID();
        when(templateMapper.selectOne(any())).thenReturn(null).thenReturn(buildTemplate(id, "demo", null));
        assertEquals(PlatformAdminErrorCode.PROMPT_NOT_FOUND_BY_CODE.messageCode(),
                assertThrows(BusinessException.class, () -> service.getPublishedByCode("demo", "t")).getMessageCode());
        assertEquals(PlatformAdminErrorCode.PROMPT_UNPUBLISHED_BY_CODE.messageCode(),
                assertThrows(BusinessException.class, () -> service.getPublishedByCode("demo", "t")).getMessageCode());
        assertEquals(PlatformAdminErrorCode.PROMPT_VERSION_NOT_FOUND.messageCode(),
                assertThrows(BusinessException.class, () -> service.getByVersionId(id, "t")).getMessageCode());
    }

    /** 模板缺少名称和编码时拒绝创建。 */
    @Test
    void rejectsIncompleteTemplate() {
        assertThrows(BusinessException.class, () -> service.createTemplate(null));
        for (String missing : new String[]{null, " "}) {
            var noCode = new PromptService.SaveTemplateCommand(missing, "模板", null, null);
            var noName = new PromptService.SaveTemplateCommand("demo", missing, null, null);
            assertEquals(PlatformAdminErrorCode.PROMPT_TEMPLATE_CODE_REQUIRED.messageCode(),
                    assertThrows(BusinessException.class, () -> service.createTemplate(noCode)).getMessageCode());
            assertEquals(PlatformAdminErrorCode.PROMPT_TEMPLATE_NAME_REQUIRED.messageCode(),
                    assertThrows(BusinessException.class, () -> service.createTemplate(noName)).getMessageCode());
        }
    }

    /**
     * 旧数据缺少有效变量声明时从模板提取，缺失值保留原占位符。
     * @param json 历史变量和参数配置
     */
    @ParameterizedTest
    @ValueSource(strings = {"null", " ", "broken"})
    void rendersDespiteMissingMetadata(String json) {
        UUID app = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var version = buildVersion(id, app, 1, "{{x}} {{y}}", "{{x}}");
        version.setVariablesSchema(json);
        version.setModelParams(json);
        when(templateMapper.selectOne(any())).thenReturn(buildTemplate(app, "demo", id));
        when(versionMapper.selectOne(any())).thenReturn(version);
        Map<String, Object> vars = new HashMap<>();
        vars.put(" x ", 3);
        vars.put("y", null);
        vars.put(" ", "ignored");
        vars.put(null, "ignored");
        var result = service.render(new PromptRenderRequest("tenant-a", "demo", null, vars));
        assertEquals("3 {{y}}", result.renderedSystemPrompt());
        assertEquals("3", result.renderedUserPrompt());
        assertEquals(List.of("y"), result.missingVariables());
        assertEquals(Map.of(), result.modelParams());
        when(templateMapper.selectList(any())).thenReturn(List.of(buildTemplate(app, "demo", id)));
        var item = service.listTemplates(null).getFirst();
        assertEquals(List.of(), item.get("publishedVariables"));
        assertEquals(Map.of(), item.get("publishedModelParams"));
    }
}
