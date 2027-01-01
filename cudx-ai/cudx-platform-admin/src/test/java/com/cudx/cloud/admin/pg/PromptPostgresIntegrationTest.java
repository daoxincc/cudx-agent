package com.cudx.cloud.admin.pg;

import com.cudx.cloud.admin.enums.PlatformAdminErrorCode;

import com.cudx.cloud.admin.service.PromptService;
import com.cudx.cloud.admin.service.impl.PromptServiceImpl;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 使用独立数据库连接验证模板写入、发布和删除的事务边界。 */
@ExtendWith(PlatformAdminPostgresEnvAvailableCondition.class)
@Import(PromptServiceImpl.class)
@SpringBootTest(classes = PlatformAdminPgTestApplication.class, properties = {
        "spring.main.web-application-type=none", "spring.cloud.nacos.config.enabled=false",
        "spring.cloud.nacos.discovery.enabled=false"
})
class PromptPostgresIntegrationTest extends PlatformAdminPostgresSupport {

    private final String tenant = "prompt_" + UuidV7Util.nextId();

    @Autowired
    private PromptService prompts;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TransactionTemplate transactions;

    private UUID template;

    /** 通过真实业务入口初始化已发布的第一版。 */
    @BeforeEach
    void setUp() {
        assertTrue(AopUtils.isAopProxy(prompts));
        UserContextHolder.set(new UserContext("editor", "editor", tenant, Set.of(), Set.of(), false,
                null, null, DataScopeType.ALL, Set.of()));
        template = prompts.createTemplate(new PromptService.SaveTemplateCommand("demo", "原模板", null, null));
    }

    /** 仅清理本次测试租户。 */
    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        jdbc.update("DELETE FROM platform_admin.prompt_version WHERE tenant_id IN (?, ?)", tenant, "b_" + tenant);
        jdbc.update("DELETE FROM platform_admin.prompt_template WHERE tenant_id = ?", tenant);
    }

    /** 第二个事务需要在第一笔写入提交后再计算版本号。 */
    @Test
    void concurrentVersionsAreSequential() throws Exception {
        overlap(() -> saveVersion(true), () -> saveVersion(false));
        assertEquals(List.of(3, 2, 1), prompts.listVersions(template).stream().map(v -> v.get("versionNo")).toList());
        assertEquals(2, prompts.getPublishedByCode("demo", tenant).versionNo());
    }

    /** 编辑模板基础信息不能恢复并发发布前的旧指针。 */
    @Test
    void editPreservesConcurrentPublication() throws Exception {
        UUID draft = saveVersion(false);
        overlap(() -> prompts.publishVersion(template, draft), () -> prompts.updateTemplate(template,
                new PromptService.SaveTemplateCommand("demo", "新名称", "coding", "说明")));
        var published = prompts.getPublishedByCode("demo", tenant);
        assertEquals("新名称", published.name());
        assertEquals(draft, published.versionId());
    }

    /** 删除提交后，等待写入的事务必须拒绝创建孤立版本。 */
    @Test
    void deleteRejectsPendingVersion() throws Exception {
        overlap(() -> prompts.deleteTemplate(template), () ->
                assertEquals(PlatformAdminErrorCode.PROMPT_TEMPLATE_NOT_FOUND.messageCode(),
                        assertThrows(BusinessException.class, () -> saveVersion(true)).getMessageCode()));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM platform_admin.prompt_version WHERE template_id = ?",
                Integer.class, template));
    }

    /**
     * 新建带有变量的测试版本。
     *
     * @param publish 是否立即发布
     * @return 新版本编号
     */
    private UUID saveVersion(boolean publish) {
        return prompts.createVersion(template, new PromptService.CreateVersionCommand(
                "你好 {{name}}", "", Map.of(), "修改", publish));
    }

    /**
     * 保持首个事务未提交，确认第二个事务已实际等待其锁后再提交。
     *
     * @param first 首个事务的写操作
     * @param second 另一连接上的操作
     * @throws Exception 并发任务执行失败
     */
    private void overlap(Runnable first, Runnable second) throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> pending = transactions.execute(status -> {
                first.run();
                Future<?> worker = pool.submit(UserContextHolder.wrap(second));
                await().pollInSameThread().atMost(8, TimeUnit.SECONDS).until(() -> Boolean.TRUE.equals(
                        jdbc.queryForObject("""
                                SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                                 WHERE pg_backend_pid() = ANY(pg_blocking_pids(pid)))
                                """, Boolean.class)));
                return worker;
            });
            pending.get(10, TimeUnit.SECONDS);
        }
    }

    /** 即使属于同一租户，也不能从其他模板加载版本。 */
    @Test
    void rejectsVersionFromAnotherTemplate() {
        prompts.createTemplate(new PromptService.SaveTemplateCommand("other", "其他模板", null, null));
        UUID other = prompts.getPublishedByCode("other", tenant).versionId();
        jdbc.update("UPDATE platform_admin.prompt_template SET published_version_id = ? WHERE id = ?", other, template);
        assertInvalidPublication(1L);
    }

    /** 模拟历史数据中模板与版本租户不一致，双向读取都必须校验归属。 */
    @Test
    void rejectsMismatchedTenantInBothDirections() {
        UUID version = saveVersion(true);
        String other = "b_" + tenant;
        jdbc.update("UPDATE platform_admin.prompt_version SET tenant_id = ? WHERE template_id = ?", other, template);
        assertEquals(PlatformAdminErrorCode.PROMPT_OWNER_TEMPLATE_NOT_FOUND.messageCode(),
                assertThrows(BusinessException.class, () -> prompts.getByVersionId(version, other)).getMessageCode());
        assertInvalidPublication(0L);
    }

    /**
     * 校验失效引用不会返回其他模板的发布信息。
     * @param count 本模板当前租户版本数量
     */
    private void assertInvalidPublication(long count) {
        assertEquals(PlatformAdminErrorCode.PROMPT_PUBLISHED_VERSION_NOT_FOUND.messageCode(),
                assertThrows(BusinessException.class, () -> prompts.getPublishedByCode("demo", tenant)).getMessageCode());
        var item = prompts.listTemplates("demo").getFirst();
        assertEquals(count, item.get("versionCount"));
        assertNull(item.get("publishedVersionId"));
        assertNull(item.get("publishedVersionNo"));
        assertEquals(List.of(), item.get("publishedVariables"));
        assertEquals(Map.of(), item.get("publishedModelParams"));
    }
}
