package com.cudx.cloud.admin.pg;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cudx.cloud.admin.entity.AgentAppEntity;
import com.cudx.cloud.admin.enums.PlatformAdminErrorCode;
import com.cudx.cloud.admin.entity.AgentAppVersionEntity;
import com.cudx.cloud.admin.entity.AiTokenUsageLedgerEntity;
import com.cudx.cloud.admin.entity.ModelDefinitionEntity;
import com.cudx.cloud.admin.entity.ModelProviderEntity;
import com.cudx.cloud.admin.mapper.AgentAppMapper;
import com.cudx.cloud.admin.mapper.AgentAppVersionMapper;
import com.cudx.cloud.admin.mapper.AiTokenUsageLedgerMapper;
import com.cudx.cloud.admin.mapper.ModelDefinitionMapper;
import com.cudx.cloud.admin.mapper.ModelProviderMapper;
import com.cudx.cloud.admin.service.PromptService;
import com.cudx.cloud.admin.service.AgentAppService;
import com.cudx.cloud.admin.service.impl.AgentAppServiceImpl;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AI 平台治理服务真实 PostgreSQL 18 集成测试：
 * 1. 验证停用 Agent 运行期解析拒绝与跨租户隔离；
 * 2. 验证模型与供应商停用/跨租户时的真实 JOIN 过滤与默认模型回退；
 * 3. 验证 {@code ai_token_usage_ledger} 的 {@code ON CONFLICT ... DO UPDATE} 原子累加与租户隔离。
 */
@ExtendWith(PlatformAdminPostgresEnvAvailableCondition.class)
@Import(AgentAppServiceImpl.class)
@SpringBootTest(
        classes = PlatformAdminPgTestApplication.class,
        properties = {
                "spring.main.web-application-type=none",
                "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false"
        }
)
class PlatformAdminPostgresIntegrationTest extends PlatformAdminPostgresSupport {

    private static final String TENANT_A = "tc_admin_pg_a_" + UuidV7Util.nextId();
    private static final String TENANT_B = "tc_admin_pg_b_" + UuidV7Util.nextId();

    @Autowired
    private AgentAppMapper appMapper;

    @Autowired
    private AgentAppVersionMapper versionMapper;

    @MockitoBean
    private PromptService promptService;

    @Autowired
    private ModelProviderMapper providerMapper;

    @Autowired
    private ModelDefinitionMapper modelDefinitionMapper;

    @Autowired
    private AiTokenUsageLedgerMapper ledgerMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private AgentAppServiceImpl agentAppService;

    @BeforeEach
    void setUp() {
        UserContextHolder.clear();
        cleanTestData();
        assertTrue(AopUtils.isAopProxy(agentAppService), "应用服务必须使用事务代理");
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        cleanTestData();
    }

    @Test
    @DisplayName("真实 DB：停用（DISABLED）Agent 在运行期按 ID/Code 解析必须返回 403，且跨租户不可访问")
    void disabledAgent_isBlockedFromRuntimeResolutionAndTenantIsolated() {
        UUID appId = UuidV7Util.nextId();
        UUID verId = UuidV7Util.nextId();
        String appCode = "it_agent_" + appId.toString().substring(0, 8);

        AgentAppEntity app = new AgentAppEntity();
        app.setId(appId);
        app.setTenantId(TENANT_A);
        app.setOrgId(UuidV7Util.nextId());
        app.setAppCode(appCode);
        app.setName("停用测试 Agent");
        app.setMode("REACT");
        app.setVisibility("TENANT");
        app.setPublishedVersionId(verId);
        app.setStatus("ACTIVE");
        app.setCreatedBy("u-owner");
        app.setCreatedAt(OffsetDateTime.now());
        app.setUpdatedAt(OffsetDateTime.now());
        appMapper.insert(app);

        AgentAppVersionEntity version = new AgentAppVersionEntity();
        version.setId(verId);
        version.setAppId(appId);
        version.setTenantId(TENANT_A);
        version.setVersionNo(1);
        version.setDraft(false);
        version.setSystemPromptOverride("你是测试助手");
        version.setPublishedAt(OffsetDateTime.now());
        version.setCreatedBy("u-owner");
        version.setCreatedAt(OffsetDateTime.now());
        versionMapper.insert(version);

        UserContextHolder.set(new UserContext(
                "u-owner", "owner", TENANT_A,
                Set.of("ADMIN"), Set.of("agent:app:list"), true,
                null, null, DataScopeType.ALL, Set.of()
        ));
        // 启用态正常解析
        assertNotNull(agentAppService.resolveRuntimeConfig(appId, TENANT_A, false));
        assertNotNull(agentAppService.resolveRuntimeConfigByCode(appCode, TENANT_A));

        // 跨租户调用必须返回 404（按 tenantId 查不到）
        BusinessException crossTenant = assertThrows(BusinessException.class,
                () -> agentAppService.resolveRuntimeConfig(appId, TENANT_B, false));
        assertEquals(404, crossTenant.getCode());

        // 停用 Agent 后，运行期按 ID 与按 Code 解析均必须返回 403
        jdbcTemplate.update("UPDATE platform_admin.agent_app SET status = 'DISABLED' WHERE id = ?", appId);
        BusinessException byIdEx = assertThrows(BusinessException.class,
                () -> agentAppService.resolveRuntimeConfig(appId, TENANT_A, false));
        assertEquals(403, byIdEx.getCode());

        BusinessException byCodeEx = assertThrows(BusinessException.class,
                () -> agentAppService.resolveRuntimeConfigByCode(appCode, TENANT_A));
        assertEquals(403, byCodeEx.getCode());
    }

    @Test
    @DisplayName("真实 DB：供应商或模型停用后运行期 JOIN 过滤必须排除，默认模型停用后自动回退至次优启用模型")
    void modelRuntimeJoin_filtersDisabledProviderAndFallsBackToActiveModel() {
        UUID providerActive = insertProvider(TENANT_A, "p-active", true);
        UUID providerDisabled = insertProvider(TENANT_A, "p-disabled", false);
        UUID providerTenantB = insertProvider(TENANT_B, "p-tenant-b", true);

        UUID defaultModel = insertModel(TENANT_A, providerActive, "gpt-default", true, true);
        UUID fallbackModel = insertModel(TENANT_A, providerActive, "gpt-fallback", false, true);
        UUID modelUnderDisabledProvider = insertModel(TENANT_A, providerDisabled, "gpt-dead-provider", true, true);
        insertModel(TENANT_B, providerTenantB, "gpt-tenant-b", true, true);

        // 停用供应商下的模型即使自身 enabled=true 也绝不可被解析
        assertTrue(modelDefinitionMapper.selectRuntimeConfigById(TENANT_A, modelUnderDisabledProvider).isEmpty());
        // 跨租户查不到租户 A 模型
        assertTrue(modelDefinitionMapper.selectRuntimeConfigById(TENANT_B, defaultModel).isEmpty());

        // 默认模型启用时优先命中默认模型
        List<Map<String, Object>> picked1 = modelDefinitionMapper.selectDefaultRuntimeConfigByType(TENANT_A, "CHAT");
        assertEquals(1, picked1.size());
        assertEquals("gpt-default", picked1.get(0).get("model_name"));

        // 停用默认模型后，自动回退到同租户启用中的次优模型
        jdbcTemplate.update("UPDATE platform_admin.model_definition SET enabled = FALSE WHERE id = ?", defaultModel);
        List<Map<String, Object>> picked2 = modelDefinitionMapper.selectDefaultRuntimeConfigByType(TENANT_A, "CHAT");
        assertEquals(1, picked2.size());
        assertEquals("gpt-fallback", picked2.get(0).get("model_name"));
        assertEquals(fallbackModel, picked2.get(0).get("id"));
    }

    @Test
    @DisplayName("真实 DB：ai_token_usage_ledger 的 ON CONFLICT UPSERT 原子累加准确且按租户严格隔离")
    void tokenLedgerUpsert_accumulatesAtomicallyAndIsolatesTenants() {
        ledgerMapper.upsertIncrement(buildLedgerDelta(TENANT_A, "u-1", "2026-12-28", 100L, 50L, 150L, new BigDecimal("0.015")));
        ledgerMapper.upsertIncrement(buildLedgerDelta(TENANT_A, "u-1", "2026-12-28", 200L, 100L, 300L, new BigDecimal("0.030")));
        ledgerMapper.upsertIncrement(buildLedgerDelta(TENANT_B, "u-1", "2026-12-28", 900L, 100L, 1000L, new BigDecimal("0.100")));

        AiTokenUsageLedgerEntity rowA = ledgerMapper.selectOne(new LambdaQueryWrapper<AiTokenUsageLedgerEntity>()
                .eq(AiTokenUsageLedgerEntity::getTenantId, TENANT_A)
                .eq(AiTokenUsageLedgerEntity::getOwnerId, "u-1"));
        assertNotNull(rowA);
        assertEquals(300L, rowA.getPromptTokens());
        assertEquals(150L, rowA.getCompletionTokens());
        assertEquals(450L, rowA.getTotalTokens());
        assertEquals(2, rowA.getRequestCount());
        assertEquals(0, new BigDecimal("0.045").compareTo(rowA.getEstimatedCost()));

        AiTokenUsageLedgerEntity rowB = ledgerMapper.selectOne(new LambdaQueryWrapper<AiTokenUsageLedgerEntity>()
                .eq(AiTokenUsageLedgerEntity::getTenantId, TENANT_B)
                .eq(AiTokenUsageLedgerEntity::getOwnerId, "u-1"));
        assertNotNull(rowB);
        assertEquals(1000L, rowB.getTotalTokens());
        assertEquals(1, rowB.getRequestCount());
    }

    private UUID insertProvider(String tenantId, String name, boolean enabled) {
        UUID id = UuidV7Util.nextId();
        ModelProviderEntity p = new ModelProviderEntity();
        p.setId(id);
        p.setTenantId(tenantId);
        p.setName(name + "-" + id.toString().substring(0, 6));
        p.setProviderType("OPENAI_COMPATIBLE");
        p.setBaseUrl("https://api.example.com/v1");
        p.setApiKey("enc-dummy");
        p.setTimeoutMs(30000);
        p.setMaxRetries(1);
        p.setEnabled(enabled);
        p.setHealthStatus("UP");
        p.setCreatedAt(OffsetDateTime.now());
        p.setUpdatedAt(OffsetDateTime.now());
        providerMapper.insert(p);
        return id;
    }

    private UUID insertModel(String tenantId, UUID providerId, String modelName, boolean isDefault, boolean enabled) {
        UUID id = UuidV7Util.nextId();
        ModelDefinitionEntity m = new ModelDefinitionEntity();
        m.setId(id);
        m.setTenantId(tenantId);
        m.setProviderId(providerId);
        m.setModelName(modelName);
        m.setDisplayName(modelName);
        m.setModelType("CHAT");
        m.setSupportsToolCalling(true);
        m.setSupportsThinking(false);
        m.setContextWindow(128000);
        m.setInputPricePer1k(BigDecimal.ZERO);
        m.setOutputPricePer1k(BigDecimal.ZERO);
        m.setCachedPricePer1k(BigDecimal.ZERO);
        m.setCurrency("CNY");
        m.setRateLimitRpm(0);
        m.setRateLimitTpm(0);
        m.setDefaultModel(isDefault);
        m.setEnabled(enabled);
        m.setCreatedAt(OffsetDateTime.now());
        m.setUpdatedAt(OffsetDateTime.now());
        modelDefinitionMapper.insert(m);
        return id;
    }

    private AiTokenUsageLedgerEntity buildLedgerDelta(String tenantId, String ownerId, String periodKey,
                                                      long prompt, long completion, long total, BigDecimal cost) {
        AiTokenUsageLedgerEntity e = new AiTokenUsageLedgerEntity();
        e.setId(UuidV7Util.nextId());
        e.setTenantId(tenantId);
        e.setUsageScene("CHAT");
        e.setOwnerType("USER");
        e.setOwnerId(ownerId);
        e.setOwnerName("测试用户");
        e.setPeriodType("DAY");
        e.setPeriodKey(periodKey);
        e.setPromptTokens(prompt);
        e.setCompletionTokens(completion);
        e.setCachedTokens(0L);
        e.setTotalTokens(total);
        e.setEstimatedCost(cost);
        e.setRequestCount(1);
        return e;
    }

    private void cleanTestData() {
        jdbcTemplate.update("DELETE FROM platform_admin.agent_app_version_asset WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
        jdbcTemplate.update("DELETE FROM platform_admin.agent_app_version WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
        jdbcTemplate.update("DELETE FROM platform_admin.agent_app WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
        jdbcTemplate.update("DELETE FROM platform_admin.model_definition WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
        jdbcTemplate.update("DELETE FROM platform_admin.model_provider WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
        jdbcTemplate.update("DELETE FROM platform_admin.ai_token_usage_ledger WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
    }

    /**
     * 生成独立应用，模拟历史发布指针和版本归属异常。
     * @param version 目标版本主键
     * @return 应用主键
     */
    private UUID insertApp(UUID version) {
        UUID id = UuidV7Util.nextId();
        jdbcTemplate.update("""
                INSERT INTO platform_admin.agent_app (id, tenant_id, app_code, name, published_version_id, status)
                VALUES (?, ?, ?, '测试应用', ?, 'ACTIVE')
                """, id, TENANT_A, id.toString(), version);
        return id;
    }

    /**
     * 失效发布指针不能加载草稿或其他应用、租户的版本。
     * @param mismatch 错误关联类型
     */
    @ParameterizedTest
    @ValueSource(strings = {"draft", "tenant", "app"})
    void rejectsInvalidPublishedVersion(String mismatch) {
        UUID version = UuidV7Util.nextId();
        UUID app = insertApp(version);
        jdbcTemplate.update("""
                INSERT INTO platform_admin.agent_app_version (id, tenant_id, app_id, version_no, is_draft)
                VALUES (?, ?, ?, 1, ?)
                """, version, "tenant".equals(mismatch) ? TENANT_B : TENANT_A,
                "app".equals(mismatch) ? UuidV7Util.nextId() : app, "draft".equals(mismatch));
        assertEquals(PlatformAdminErrorCode.AGENT_VERSION_NOT_FOUND.messageCode(),
                assertThrows(BusinessException.class,
                        () -> agentAppService.resolveRuntimeConfigByVersion(app, version, TENANT_A)).getMessageCode());
        assertEquals(PlatformAdminErrorCode.AGENT_UNPUBLISHED.messageCode(),
                assertThrows(BusinessException.class,
                        () -> agentAppService.resolveRuntimeConfig(app, TENANT_A, false)).getMessageCode());
        assertEquals(PlatformAdminErrorCode.AGENT_PUBLISHED_VERSION_NOT_FOUND.messageCode(),
                assertThrows(BusinessException.class,
                        () -> agentAppService.resolveRuntimeConfigByCode(app.toString(), TENANT_A)).getMessageCode());
        assertTrue(agentAppService.listPublishedRuntimeConfigs(TENANT_A).isEmpty());
    }

    /** 有效绑定按类型和排序读取，不混入错误租户或应用的工具。 */
    @Test
    void runtimeAssetsBelongToCurrentApplication() {
        UUID version = UuidV7Util.nextId();
        UUID app = insertApp(version);
        UUID kb = UuidV7Util.nextId();
        jdbcTemplate.update("""
                INSERT INTO platform_admin.agent_app_version (id, tenant_id, app_id, version_no, is_draft)
                VALUES (?, ?, ?, 1, FALSE)
                """, version, TENANT_A, app);
        jdbcTemplate.update("""
                INSERT INTO platform_admin.agent_app_version_asset
                    (tenant_id, app_id, version_id, asset_type, asset_id, sort_order)
                VALUES (?, ?, ?, 'TOOL', 'foreign', 0), (?, ?, ?, 'TOOL', 'other', 0)
                """, TENANT_B, app, version, TENANT_A, UuidV7Util.nextId(), version);
        for (String binding : List.of("TOOL:b", "TOOL:a", "TOOL: ", "MCP:server", "KB:" + kb,
                "KB:invalid", "SKILL:skill", "UNKNOWN:ignored")) {
            String[] parts = binding.split(":", 2);
            jdbcTemplate.update("""
                    INSERT INTO platform_admin.agent_app_version_asset
                        (tenant_id, app_id, version_id, asset_type, asset_id, sort_order)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, TENANT_A, app, version, parts[0], parts[1], binding.equals("TOOL:b") ? 2 : 1);
        }
        var runtime = agentAppService.resolveRuntimeConfigByVersion(app, version, TENANT_A);
        assertEquals(List.of("a", "b"), runtime.toolCodes());
        assertEquals(List.of("server"), runtime.mcpServerIds());
        assertEquals(List.of(kb), runtime.kbIds());
        assertEquals(List.of("skill"), runtime.skillNames());
        assertEquals(runtime, agentAppService.listPublishedRuntimeConfigs(TENANT_A).getFirst());
    }

    /** 以当前租户的管理员身份编辑应用。 */
    private void loginEditor() {
        UserContextHolder.set(new UserContext("owner", "owner", TENANT_A, Set.of(), Set.of(),
                true, null, null, DataScopeType.ALL, Set.of()));
    }

    /** 元数据编辑只写入指定字段，空值保留可选配置及发布指针。 */
    @Test
    void metadataDoesNotReplacePublishedVersion() {
        loginEditor();
        UUID version = UuidV7Util.nextId();
        UUID app = insertApp(version);
        agentAppService.updateAppMeta(app, new AgentAppService.SaveAppCommand(
                "ignored", " first ", " Star ", " desc ", "REACT", "ORG", "DISABLED"));
        var first = appMapper.selectById(app);
        assertEquals("DISABLED", first.getStatus());
        assertEquals("desc", first.getDescription());
        for (String empty : new String[]{null, " "}) {
            agentAppService.updateAppMeta(app, new AgentAppService.SaveAppCommand(
                    "ignored", " next ", empty, null, empty, empty, empty));
            var saved = appMapper.selectById(app);
            assertEquals("next", saved.getName());
            assertEquals("Star", saved.getIcon());
            assertEquals("ORG", saved.getVisibility());
            assertEquals("REACT", saved.getMode());
            assertEquals("DISABLED", saved.getStatus());
            assertEquals(version, saved.getPublishedVersionId());
        }
    }

    /**
     * 从数据库重新加载草稿，核对采样和上下文边界。
     * @param temperature 采样温度
     * @param topP 核采样阈值
     * @param messages 消息数
     * @param chars 字符数
     */
    @ParameterizedTest
    @CsvSource({"0,0.01,0,1000", "2,1,20,4000", "-0.1,0,-1,999", "2.1,1.1,-1,0", "0,1.1,-1,1000"})
    void draftSettingsRoundTrip(double temperature, double topP, int messages, int chars) {
        loginEditor();
        UUID app = insertApp(null);
        agentAppService.saveDraft(app, new AgentAppService.SaveDraftCommand(
                null, null, null, null, null, null, null, false, false, null, null,
                temperature, topP, messages, chars));
        var draft = (Map<?, ?>) agentAppService.getAppDetail(app).get("draft");
        assertEquals(temperature >= 0 && temperature <= 2 ? temperature : null, draft.get("temperature"));
        assertEquals(topP > 0 && topP <= 1 ? topP : null, draft.get("topP"));
        assertEquals(messages >= 0 ? messages : null, draft.get("contextMaxMessages"));
        assertEquals(chars >= 1000 ? chars : null, draft.get("contextMaxChars"));
        assertEquals(List.of(), draft.get("suggestedQuestions"));
        assertEquals(List.of(), draft.get("toolCodes"));
        assertEquals(false, draft.get("memoryEnabled"));
        assertThrows(BusinessException.class, () -> agentAppService.resolveRuntimeConfigByCode(app.toString(), TENANT_A));
        assertNotNull(agentAppService.resolveRuntimeConfig(app, TENANT_A, true));
    }
}
