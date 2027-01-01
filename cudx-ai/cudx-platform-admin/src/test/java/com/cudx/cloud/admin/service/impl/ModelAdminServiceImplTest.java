package com.cudx.cloud.admin.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.admin.entity.ModelDefinitionEntity;
import com.cudx.cloud.admin.entity.ModelProviderEntity;
import com.cudx.cloud.admin.enums.PlatformAdminErrorCode;
import com.cudx.cloud.admin.mapper.ModelDefinitionMapper;
import com.cudx.cloud.admin.mapper.ModelProviderMapper;
import com.cudx.cloud.admin.service.ModelAdminService;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.api.admin.dto.ModelRuntimeConfig;
import com.cudx.cloud.api.admin.enums.ModelType;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.SecretCryptoUtil;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.sun.net.httpserver.HttpServer;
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
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link ModelAdminServiceImpl} 模型供应商、模型定义及远程模型发现单元测试。
 */
@ExtendWith(MockitoExtension.class)
class ModelAdminServiceImplTest {

    private static final String MASTER_KEY = "unit-test-master-key-for-model-admin-2026";

    @Mock
    private ModelProviderMapper providerMapper;
    @Mock
    private ModelDefinitionMapper definitionMapper;

    private ModelAdminServiceImpl service;
    private HttpServer mockServer;
    private String baseUrl;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MybatisConfiguration config = new MybatisConfiguration();
        config.getTypeHandlerRegistry().register(UUID.class, ObjectTypeHandler.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ModelProviderEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ModelDefinitionEntity.class);
    }

    @BeforeEach
    void setUp() throws Exception {
        service = new ModelAdminServiceImpl(providerMapper, definitionMapper, MASTER_KEY);
        UserContextHolder.set(new UserContext(
                "u-1", "admin", "tenant-a", Set.of("ADMIN"), Set.of("*"),
                true, UUID.randomUUID().toString(), "ORG1", DataScopeType.ALL, Set.of()));

        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/v1/models", exchange -> {
            String json = """
                    {"data":[
                      {"id":"deepseek-r1","owned_by":"deepseek"},
                      {"id":"bge-m3-embed","owned_by":"baai"},
                      {"id":"bge-reranker-v2","owned_by":"baai"}
                    ]}
                    """;
            writeJson(exchange, 200, json);
        });
        mockServer.createContext("/api/tags", exchange -> {
            String json = """
                    {"models":[
                      {"name":"qwen2.5:7b","capabilities":["completion","tools"]},
                      {"name":"nomic-embed-text","capabilities":["embedding"]}
                    ]}
                    """;
            writeJson(exchange, 200, json);
        });
        mockServer.createContext("/health", exchange -> writeJson(exchange, 200, "{\"ok\":true}"));
        mockServer.createContext("/info", exchange -> writeJson(exchange, 200,
                "{\"model_id\":\"BAAI/bge-reranker-large\",\"model_type\":{\"reranker\":{}}}"));
        mockServer.start();
        baseUrl = "http://127.0.0.1:" + mockServer.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        if (mockServer != null) {
            mockServer.stop(0);
        }
    }

    @Test
    @DisplayName("供应商 CRUD、自定义探活路径校验、启用切换与级联删除应正确执行")
    void providerCrudAndHealthProbe() {
        when(providerMapper.selectMaskedProviders("tenant-a")).thenReturn(List.of(Map.of("name", "OpenAI")));
        assertEquals(1, service.listProviders().size());

        // 非法探活路径与空名称拦截
        assertThrows(BusinessException.class, () -> service.createProvider(
                new ModelAdminService.SaveProviderCommand("", "OPENAI_COMPATIBLE", baseUrl, null, "sk-1", 30000, 2)));
        assertThrows(BusinessException.class, () -> service.createProvider(
                new ModelAdminService.SaveProviderCommand("p1", "OPENAI_COMPATIBLE", baseUrl, "http://evil.com/x", "sk-1", 30000, 2)));

        UUID pid = service.createProvider(new ModelAdminService.SaveProviderCommand(
                "OpenAI", "OPENAI_COMPATIBLE", baseUrl, "health", "sk-real-key", 15000, 1));
        assertNotNull(pid);
        verify(providerMapper).insert(any(ModelProviderEntity.class));

        ModelProviderEntity provider = buildProvider(pid, "OPENAI_COMPATIBLE", baseUrl);
        when(providerMapper.selectOne(any())).thenReturn(provider);

        service.updateProvider(pid, new ModelAdminService.SaveProviderCommand(
                "OpenAI v2", "OPENAI_COMPATIBLE", baseUrl, "/v1/models", "sk-new-key", 20000, 3));
        verify(providerMapper).updateById(provider);

        service.toggleProviderEnabled(pid, false);

        // 连通性探活成功 + 失败场景
        ModelAdminService.ProviderHealthResult upRes = service.testProviderConnection(pid);
        assertTrue(upRes.reachable());
        assertEquals("UP", upRes.healthStatus());

        provider.setBaseUrl("http://127.0.0.1:1");
        ModelAdminService.ProviderHealthResult downRes = service.testProviderConnection(pid);
        assertFalse(downRes.reachable());
        assertEquals("DOWN", downRes.healthStatus());

        service.deleteProvider(pid);
        verify(definitionMapper).delete(any());
        verify(providerMapper).delete(any());
    }

    @Test
    @DisplayName("模型定义 CRUD、默认模型切换与批量幂等导入应正常运行")
    void modelCrudAndBatchImport() {
        UUID pid = UUID.randomUUID();
        UUID mid = UUID.randomUUID();
        ModelProviderEntity provider = buildProvider(pid, "OPENAI_COMPATIBLE", baseUrl);
        ModelDefinitionEntity model = new ModelDefinitionEntity();
        model.setId(mid);
        model.setTenantId("tenant-a");
        model.setProviderId(pid);
        model.setModelType("CHAT");

        when(definitionMapper.selectModelsWithProvider("tenant-a")).thenReturn(List.of(Map.of("model_name", "gpt-4o")));
        assertEquals(1, service.listModels().size());

        when(providerMapper.selectOne(any())).thenReturn(provider);
        ModelAdminService.SaveModelCommand saveCmd = new ModelAdminService.SaveModelCommand(
                pid, "gpt-4o", "", "CHAT", true, false, 64000,
                BigDecimal.valueOf(0.01), BigDecimal.valueOf(0.03), BigDecimal.ZERO, "USD", 60, 100000, true);
        assertNotNull(service.createModel(saveCmd));
        verify(definitionMapper).insert(any(ModelDefinitionEntity.class));

        when(definitionMapper.selectOne(any())).thenReturn(model);
        service.updateModel(mid, saveCmd);
        verify(definitionMapper).updateById(model);

        service.toggleModelEnabled(mid, false);
        service.setDefaultModel(mid);

        when(definitionMapper.delete(any())).thenReturn(1, 0);
        service.deleteModel(mid);
        assertThrows(BusinessException.class, () -> service.deleteModel(mid));

        // 批量导入（跳过已存在模型）
        ModelDefinitionEntity existed = new ModelDefinitionEntity();
        existed.setModelName("gpt-4o");
        when(definitionMapper.selectList(any())).thenReturn(List.of(existed));
        List<String> imported = service.importModels(pid, List.of(
                new ModelAdminService.ImportModelCommand("gpt-4o", null, "CHAT", true, false),
                new ModelAdminService.ImportModelCommand("deepseek-r1", "DeepSeek R1", "CHAT", true, true)
        ));
        assertEquals(List.of("deepseek-r1"), imported);
        assertThrows(BusinessException.class, () -> service.importModels(pid, List.of()));
    }

    @Test
    @DisplayName("远程模型发现（OpenAI / Ollama / TEI）与 Ollama 同步、运行期配置解析应正常工作")
    void remoteDiscoveryOllamaSyncAndRuntimeResolve() {
        UUID openaiId = UUID.randomUUID();
        ModelProviderEntity openaiProvider = buildProvider(openaiId, "OPENAI_COMPATIBLE", baseUrl);
        when(providerMapper.selectOne(any())).thenReturn(openaiProvider);
        when(definitionMapper.selectList(any())).thenReturn(List.of());

        List<ModelAdminService.RemoteModelItem> openaiModels = service.fetchRemoteModels(openaiId);
        assertEquals(3, openaiModels.size());
        assertTrue(openaiModels.stream().anyMatch(m -> "deepseek-r1".equals(m.modelName()) && m.supportsThinking()));
        assertTrue(openaiModels.stream().anyMatch(m -> "bge-m3-embed".equals(m.modelName()) && "EMBEDDING".equals(m.modelType())));
        assertTrue(openaiModels.stream().anyMatch(m -> "bge-reranker-v2".equals(m.modelName()) && "RERANK".equals(m.modelType())));

        UUID teiId = UUID.randomUUID();
        ModelProviderEntity teiProvider = buildProvider(teiId, "TEI", baseUrl + "/v1/rerank");
        when(providerMapper.selectOne(any())).thenReturn(teiProvider);
        List<ModelAdminService.RemoteModelItem> teiModels = service.fetchRemoteModels(teiId);
        assertEquals(1, teiModels.size());
        assertEquals("RERANK", teiModels.getFirst().modelType());

        UUID ollamaId = UUID.randomUUID();
        ModelProviderEntity ollamaProvider = buildProvider(ollamaId, "OLLAMA", baseUrl);
        when(providerMapper.selectOne(any())).thenReturn(ollamaProvider);
        when(definitionMapper.selectCount(any())).thenReturn(0L, 1L);
        List<String> synced = service.syncOllamaModels(ollamaId);
        assertEquals(List.of("qwen2.5:7b", "nomic-embed-text"), synced);

        // 运行期模型配置解析（含密钥解密）
        UUID mid = UUID.randomUUID();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", mid);
        row.put("provider_id", openaiId);
        row.put("provider_type", "OPENAI_COMPATIBLE");
        row.put("base_url", baseUrl);
        row.put("api_key", SecretCryptoUtil.encrypt("sk-decrypted", MASTER_KEY));
        row.put("model_name", "deepseek-r1");
        row.put("display_name", "DeepSeek R1");
        row.put("model_type", "CHAT");
        row.put("supports_tool_calling", true);
        row.put("supports_thinking", true);
        row.put("context_window", 65536);
        row.put("input_price_per_1k", BigDecimal.valueOf(0.002));
        row.put("output_price_per_1k", BigDecimal.valueOf(0.008));
        row.put("timeout_ms", 30000);

        when(definitionMapper.selectRuntimeConfigById(eq("tenant-a"), eq(mid))).thenReturn(List.of(row));
        ModelRuntimeConfig cfg = service.resolveRuntimeConfig(mid, "tenant-a");
        assertEquals("sk-decrypted", cfg.apiKey());
        assertEquals("deepseek-r1", cfg.modelName());

        when(definitionMapper.selectDefaultRuntimeConfigByType("tenant-a", "EMBEDDING")).thenReturn(List.of(row));
        assertNotNull(service.resolveDefaultRuntimeConfigByType(ModelType.EMBEDDING, "tenant-a"));

        when(definitionMapper.selectDefaultRuntimeConfigByType("tenant-a", "RERANK")).thenReturn(List.of());
        assertThrows(BusinessException.class, () -> service.resolveDefaultRuntimeConfigByType(ModelType.RERANK, "tenant-a"));
        assertThrows(BusinessException.class, () -> service.resolveRuntimeConfig(mid, ""));
    }

    private ModelProviderEntity buildProvider(UUID id, String type, String url) {
        ModelProviderEntity e = new ModelProviderEntity();
        e.setId(id);
        e.setTenantId("tenant-a");
        e.setName(type);
        e.setProviderType(type);
        e.setBaseUrl(url);
        e.setApiKey(SecretCryptoUtil.encrypt("sk-test", MASTER_KEY));
        return e;
    }

    private void writeJson(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    /**
     * 探活路径只接受站内且不含空白和上级目录的路径。
     * @param path 不合法路径
     */
    @ParameterizedTest
    @ValueSource(strings = {"//example.invalid", "../health", "a b", "a\rb", "a\nb"})
    void rejectsInvalidProbePaths(String path) {
        var cmd = new ModelAdminService.SaveProviderCommand("test", "OLLAMA", baseUrl, path, null, null, null);
        assertEquals(PlatformAdminErrorCode.PROVIDER_HEALTH_PATH_INVALID.messageCode(),
                assertThrows(BusinessException.class, () -> service.createProvider(cmd)).getMessageCode());
    }

    /** 兼容列表使用名称兜底，过滤残缺条目，重名模型保留首次发现的信息。 */
    @Test
    void compatibleDiscoveryDeduplicatesAndDetectsCapabilities() {
        UUID id = UUID.randomUUID();
        var provider = buildProvider(id, "OPENAI_COMPATIBLE", baseUrl + "/alt/v1");
        provider.setApiKey(null);
        when(providerMapper.selectOne(any())).thenReturn(provider);
        mockServer.createContext("/alt/v1/models", exchange -> writeJson(exchange, 200, """
                {"models":[null,42,{},{"id":" "},{"name":" o3-mini "},{"id":"o3-mini","owned_by":"late"},
                  {"id":"o1"},{"id":"o4"},{"id":"qwq"},{"id":"reasoner"},{"id":"thinking"},
                  {"id":"bge-m3"},{"id":"chat"}]}
                """));
        var existing = new ModelDefinitionEntity();
        existing.setModelName("o3-mini");
        when(definitionMapper.selectList(any())).thenReturn(List.of(existing));
        var models = service.fetchRemoteModels(id);
        assertEquals(8, models.size());
        assertEquals(new ModelAdminService.RemoteModelItem("o3-mini", "o3-mini", "CHAT", true, true, null, true),
                models.stream().filter(m -> m.modelName().equals("o3-mini")).findFirst().orElseThrow());
        assertEquals(Set.of("o1", "o3-mini", "o4", "qwq", "reasoner", "thinking"),
                models.stream().filter(ModelAdminService.RemoteModelItem::supportsThinking)
                        .map(ModelAdminService.RemoteModelItem::modelName).collect(java.util.stream.Collectors.toSet()));
        assertTrue(models.stream().anyMatch(m -> "bge-m3".equals(m.modelName()) && "EMBEDDING".equals(m.modelType())));
    }

    /** 本地模型有能力声明时以声明为准，缺失声明时按名称推断。 */
    @Test
    void localDiscoverySeparatesToolsAndThinking() {
        UUID id = UUID.randomUUID();
        when(providerMapper.selectOne(any())).thenReturn(buildProvider(id, "OLLAMA", baseUrl + "/local"));
        mockServer.createContext("/local/api/tags", exchange -> writeJson(exchange, 200, """
                {"models":[null,{},{"name":" "},{"name":"plain"},{"name":"vec","capabilities":["embedding"]},
                {"name":"multi","capabilities":["completion","embedding","THINKING"]}]}
                """));
        var models = service.fetchRemoteModels(id);
        assertEquals(3, models.size());
        assertTrue(models.contains(new ModelAdminService.RemoteModelItem(
                "plain", "plain", "CHAT", true, false, "ollama", false)));
        assertTrue(models.contains(new ModelAdminService.RemoteModelItem(
                "multi", "multi", "CHAT", false, true, "ollama", false)));
        assertTrue(models.contains(new ModelAdminService.RemoteModelItem(
                "vec", "vec", "EMBEDDING", false, false, "ollama", false)));
    }

    /** 推理服务显式声明优先于模型名，地址后缀不能重复拼接。 */
    @Test
    void teiDiscoveryUsesTypeBeforeName() {
        UUID id = UUID.randomUUID();
        var provider = buildProvider(id, "TEI", baseUrl + "/embed");
        when(providerMapper.selectOne(any())).thenReturn(provider);
        assertTrue(service.testProviderConnection(id).reachable());
        provider.setHealthCheckPath("health");
        assertTrue(service.testProviderConnection(id).reachable());
        List<String> bodies = List.of("""
                {"id":"embed","model_type":{"classifier":{}}}
                """, """
                {"id":"vec","model_type":{"embedding":{}}}
                """, """
                {"id":"foo-embed"}
                """, """
                {"id":"embed-rerank","model_type":{}}
                """, """
                {"id":"rank"}
                """);
        List<String> expected = List.of("RERANK", "EMBEDDING", "EMBEDDING", "RERANK", "RERANK");
        for (int i = 0; i < bodies.size(); i++) {
            String body = bodies.get(i);
            String path = "/tei" + i;
            mockServer.createContext(path + "/info", exchange -> writeJson(exchange, 200, body));
            provider.setBaseUrl(baseUrl + path);
            assertEquals(expected.get(i), service.fetchRemoteModels(id).getFirst().modelType(), body);
        }
    }

    /** 区分配置缺失、远程故障与空模型列表。 */
    @Test
    void distinguishesDiscoveryFailuresFromEmptyInventory() {
        UUID id = UUID.randomUUID();
        var provider = buildProvider(id, "OPENAI_COMPATIBLE", " ");
        when(providerMapper.selectOne(any())).thenReturn(provider);
        assertEquals(PlatformAdminErrorCode.PROVIDER_BASE_URL_MISSING.messageCode(),
                assertThrows(BusinessException.class, () -> service.fetchRemoteModels(id)).getMessageCode());
        provider.setBaseUrl(baseUrl + "/absent");
        assertEquals(PlatformAdminErrorCode.REMOTE_MODEL_LIST_FETCH_FAILED.messageCode(),
                assertThrows(BusinessException.class, () -> service.fetchRemoteModels(id)).getMessageCode());
        mockServer.createContext("/empty/v1/models", exchange -> writeJson(exchange, 200, "{}"));
        provider.setBaseUrl(baseUrl + "/empty");
        assertTrue(service.fetchRemoteModels(id).isEmpty());
    }

    /** 类型缺省时读取当前租户的对话模型，价格、重试和输出限制保留原值。 */
    @Test
    void mapsOptionalRuntimeSettingsAndDefaults() {
        UUID id = UUID.randomUUID();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id.toString());
        row.put("provider_name", "local");
        row.put("max_output_tokens", 128);
        row.put("cached_price_per_1k", BigDecimal.ONE);
        row.put("currency", "USD");
        row.put("max_retries", 0);
        when(definitionMapper.selectDefaultRuntimeConfigByType("tenant-a", "CHAT")).thenReturn(List.of(row));
        var config = service.resolveRuntimeConfig(null, " tenant-a ");
        assertEquals(id, config.modelDefinitionId());
        assertEquals(32768, config.contextWindow());
        assertEquals(128, config.maxOutputTokens());
        assertEquals("local", config.providerName());
        assertEquals(Map.of("cachedPricePer1k", BigDecimal.ONE, "currency", "USD", "maxRetries", 0),
                config.defaultParams());
        row.put("max_output_tokens", 0);
        org.junit.jupiter.api.Assertions.assertNull(service.resolveDefaultRuntimeConfigByType(null, "tenant-a").maxOutputTokens());
        assertThrows(BusinessException.class, () -> service.resolveDefaultRuntimeConfigByType(null, " "));
    }

    /** 同步应与预览一致，保留首条有效记录并按名称识别推理能力。 */
    @Test
    void syncNormalizesInventoryBeforeWriting() {
        UUID id = UuidV7Util.nextId();
        when(providerMapper.selectOne(any())).thenReturn(buildProvider(id, "OLLAMA", baseUrl + "/sync/"));
        mockServer.createContext("/sync/api/tags", exchange -> writeJson(exchange, 200, """
                {"models":[null,{},{"name":42},{"name":" "},{"name":" deepseek-r1 "},
                {"name":"deepseek-r1","capabilities":["embedding"]},{"name":"vec","capabilities":["EMBEDDING"]}]}
                """));

        assertEquals(List.of("deepseek-r1", "vec"), service.syncOllamaModels(id));
        var rows = ArgumentCaptor.forClass(ModelDefinitionEntity.class);
        verify(definitionMapper, times(2)).insert(rows.capture());
        var chat = rows.getAllValues().getFirst();
        assertEquals("deepseek-r1", chat.getModelName());
        assertEquals("CHAT", chat.getModelType());
        assertTrue(chat.getSupportsThinking());
        assertTrue(chat.getSupportsToolCalling());
        var vector = rows.getAllValues().getLast();
        assertEquals("vec", vector.getModelName());
        assertEquals("EMBEDDING", vector.getModelType());
        assertFalse(vector.getSupportsToolCalling());
    }

    /** 缺失供应商或服务地址时应在请求前终止。 */
    @Test
    void rejectsMissingLocalProviderOrEndpoint() {
        UUID id = UuidV7Util.nextId();
        when(providerMapper.selectOne(any())).thenReturn(null, buildProvider(id, "OLLAMA", null),
                buildProvider(id, "OLLAMA", " "));
        for (int attempt = 0; attempt < 3; attempt++) {
            assertEquals("admin.model.local_provider_not_found",
                    assertThrows(BusinessException.class, () -> service.syncOllamaModels(id)).getMessageCode());
        }
    }

    /** 批量导入跳过无效项和重复名称，缺少显示名时回退为规范化模型名。 */
    @Test
    void importsOnlyUniqueValidNames() {
        UUID id = UuidV7Util.nextId();
        when(providerMapper.selectOne(any())).thenReturn(buildProvider(id, "OLLAMA", baseUrl));
        assertEquals("admin.model.import_required",
                assertThrows(BusinessException.class, () -> service.importModels(id, null)).getMessageCode());
        var commands = java.util.Arrays.asList(null,
                new ModelAdminService.ImportModelCommand(null, null, "CHAT", false, false),
                new ModelAdminService.ImportModelCommand(" ", null, "CHAT", false, false),
                new ModelAdminService.ImportModelCommand(" alpha ", null, "CHAT", true, false),
                new ModelAdminService.ImportModelCommand("alpha", "重复", "CHAT", false, true),
                new ModelAdminService.ImportModelCommand("beta", " ", "CHAT", false, true));
        assertEquals(List.of("alpha", "beta"), service.importModels(id, commands));
        var rows = ArgumentCaptor.forClass(ModelDefinitionEntity.class);
        verify(definitionMapper, times(2)).insert(rows.capture());
        assertEquals(List.of("alpha", "beta"), rows.getAllValues().stream()
                .map(ModelDefinitionEntity::getDisplayName).toList());
        assertTrue(rows.getAllValues().getFirst().getSupportsToolCalling());
        assertFalse(rows.getAllValues().getFirst().getSupportsThinking());
    }

    /** 非本地协议的响应不得误导入其他类型的模型。 */
    @ParameterizedTest
    @ValueSource(strings = {"null", "{\"data\":[{\"id\":\"unexpected\"}]}", "{\"models\":[]}"})
    void ignoresMissingOrEmptyLocalInventory(String body) {
        UUID id = UuidV7Util.nextId();
        when(providerMapper.selectOne(any())).thenReturn(buildProvider(id, "OLLAMA", baseUrl + "/empty"));
        mockServer.createContext("/empty/api/tags", exchange -> writeJson(exchange, 200, body));

        assertTrue(service.syncOllamaModels(id).isEmpty());
        verifyNoInteractions(definitionMapper);
    }
}
