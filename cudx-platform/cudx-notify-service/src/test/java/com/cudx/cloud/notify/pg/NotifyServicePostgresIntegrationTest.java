package com.cudx.cloud.notify.pg;

import com.cudx.cloud.api.notify.NotifyStreamConstants;
import com.cudx.cloud.api.notify.config.NotifyTransportProperties;
import com.cudx.cloud.api.notify.dto.NoticeInboxItemVO;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.notify.dto.NoticeInboxQuery;
import com.cudx.cloud.notify.mq.NotifyStreamConsumer;
import com.cudx.cloud.notify.service.NotifyService;
import com.cudx.cloud.notify.push.NotifySseHub;
import com.cudx.cloud.notify.service.impl.NotifyServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 通知中心真实 PostgreSQL 18 集成测试：
 * 1. 验证 {@code biz_event_id} 幂等落库（重复投递返回同一消息 ID 且不重复写库）；
 * 2. 验证 {@code pageInbox} / {@code countUnread} / {@code markRead} / {@code deleteRecipient} 在双租户 + 双用户下的行级隔离。
 */
@ExtendWith(NotifyPostgresEnvAvailableCondition.class)
@Import(NotifyServiceImpl.class)
@SpringBootTest(
        classes = NotifyPgTestApplication.class,
        properties = {
                "spring.main.web-application-type=none",
                "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false"
        }
)
class NotifyServicePostgresIntegrationTest {

    private final String tenantA = "ntf-a-" + UUID.randomUUID();
    private final String tenantB = "ntf-b-" + UUID.randomUUID();

    private static final String EXTERNAL_URL = System.getProperty("cudx.pg.test.url", "");
    private static final String EXTERNAL_USER = System.getProperty("cudx.pg.test.username", "cudx");
    private static final String EXTERNAL_PASS = System.getProperty("cudx.pg.test.password", "cudx123456");

    private static PostgreSQLContainer pgContainer;

    @Autowired
    private NotifyService notifyService;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private StringRedisTemplate redis;

    @MockitoBean
    private NotifySseHub hub;

    static boolean isDatabaseAvailable() {
        if (!EXTERNAL_URL.isBlank()) {
            return true;
        }
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (Exception ex) {
            return false;
        }
    }

    @DynamicPropertySource
    static void registerDatasourceProperties(DynamicPropertyRegistry registry) {
        String url;
        String username;
        String password;
        if (!EXTERNAL_URL.isBlank()) {
            url = EXTERNAL_URL;
            username = EXTERNAL_USER;
            password = EXTERNAL_PASS;
        } else {
            if (pgContainer == null) {
                DockerImageName image = DockerImageName.parse("pgvector/pgvector:pg18")
                        .asCompatibleSubstituteFor("postgres");
                pgContainer = new PostgreSQLContainer(image)
                        .withDatabaseName("cudx_notify_pg_it")
                        .withUsername("cudx")
                        .withPassword("cudx123456");
                pgContainer.start();
            }
            url = pgContainer.getJdbcUrl();
            username = pgContainer.getUsername();
            password = pgContainer.getPassword();
        }
        ensureTablesInitialized(url, username, password);
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> username);
        registry.add("spring.datasource.password", () -> password);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    private static void ensureTablesInitialized(String url, String username, String password) {
        String ddl = """
                CREATE SCHEMA IF NOT EXISTS notify_center;

                CREATE TABLE IF NOT EXISTS notify_center.notify_message (
                    id           UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id    VARCHAR(64)  NOT NULL DEFAULT 'default',
                    org_id       UUID,
                    biz_event_id VARCHAR(128),
                    category     VARCHAR(32)  NOT NULL DEFAULT 'SYSTEM',
                    level        VARCHAR(16)  NOT NULL DEFAULT 'INFO',
                    channel      VARCHAR(32)  NOT NULL DEFAULT 'INBOX',
                    title        VARCHAR(200) NOT NULL,
                    content      TEXT         NOT NULL DEFAULT '',
                    biz_type     VARCHAR(64),
                    biz_id       VARCHAR(128),
                    link_url     VARCHAR(512),
                    sender_id    VARCHAR(64),
                    sender_name  VARCHAR(128) NOT NULL DEFAULT '系统通知',
                    extra_json   TEXT         NOT NULL DEFAULT '{}',
                    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE UNIQUE INDEX IF NOT EXISTS uk_notify_message_event
                    ON notify_center.notify_message (tenant_id, biz_event_id)
                    WHERE biz_event_id IS NOT NULL;

                CREATE TABLE IF NOT EXISTS notify_center.notify_recipient (
                    id           UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id    VARCHAR(64)  NOT NULL DEFAULT 'default',
                    message_id   UUID         NOT NULL,
                    recipient_id VARCHAR(64)  NOT NULL,
                    is_read      BOOLEAN      NOT NULL DEFAULT FALSE,
                    read_at      TIMESTAMPTZ,
                    deleted      BOOLEAN      NOT NULL DEFAULT FALSE,
                    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE UNIQUE INDEX IF NOT EXISTS uk_notify_recipient_msg_user
                    ON notify_center.notify_recipient (tenant_id, message_id, recipient_id);
                """;
        try (Connection conn = DriverManager.getConnection(url, username, password);
             Statement stmt = conn.createStatement()) {
            stmt.execute(ddl);
        } catch (SQLException ex) {
            throw new IllegalStateException("初始化通知中心测试表结构失败", ex);
        }
    }

    @BeforeEach
    void setUp() {
        assertTrue(AopUtils.isAopProxy(notifyService));
    }

    @AfterEach
    void tearDown() {
        cleanTestData();
    }

    @Test
    @DisplayName("真实 DB：相同 bizEventId 重复投递严格幂等，且双租户/双用户收件箱与已读/删除操作行级隔离")
    void idempotentPersistAndStrictRecipientIsolation() {
        String bizEventId = "evt-" + UUID.randomUUID();
        NoticeSendCommand cmdA = new NoticeSendCommand(
                tenantA, null, bizEventId,
                NoticeCategory.APPROVAL, NoticeLevel.INFO, NoticeChannel.INBOX,
                "审批提醒", "请处理单据 #1001", List.of("u-alice", "u-bob"),
                "WORKFLOW", "1001", "/workflow/tasks",
                "sys", "系统", Map.of()
        );
        UUID firstMsgId = notifyService.persistAndDispatch(cmdA);
        UUID duplicateMsgId = notifyService.persistAndDispatch(cmdA);
        assertEquals(firstMsgId, duplicateMsgId, "相同租户与 bizEventId 必须幂等返回同一消息 ID");

        // 租户 B 使用同一 bizEventId 与同一用户 ID，必须独立落库且互不干扰
        NoticeSendCommand cmdB = new NoticeSendCommand(
                tenantB, null, bizEventId,
                NoticeCategory.SYSTEM, NoticeLevel.WARNING, NoticeChannel.INBOX,
                "租户B公告", "独立租户消息", List.of("u-alice"),
                "SYSTEM", "2001", null,
                "sys", "系统", Map.of()
        );
        notifyService.persistAndDispatch(cmdB);

        assertEquals(1L, notifyService.countUnread(tenantA, "u-alice"));
        assertEquals(1L, notifyService.countUnread(tenantA, "u-bob"));
        assertEquals(1L, notifyService.countUnread(tenantB, "u-alice"));

        // 租户 A 的 alice 查询收件箱并标记已读，绝不影响 bob 与租户 B 的 alice
        PageResult<NoticeInboxItemVO> aliceInbox = notifyService.pageInbox(tenantA, "u-alice", new NoticeInboxQuery());
        assertEquals(1L, aliceInbox.total());
        UUID aliceRecipientId = aliceInbox.records().get(0).recipientRecordId();

        // bob 越权尝试用 alice 的 recipientId 标记已读或删除，必须无效
        notifyService.markRead(tenantA, "u-bob", aliceRecipientId);
        notifyService.deleteRecipient(tenantA, "u-bob", aliceRecipientId);
        assertEquals(1L, notifyService.countUnread(tenantA, "u-alice"), "bob 越权操作绝不能改变 alice 的未读状态");

        // alice 本人标记已读后仅自身归零
        notifyService.markRead(tenantA, "u-alice", aliceRecipientId);
        assertEquals(0L, notifyService.countUnread(tenantA, "u-alice"));
        assertEquals(1L, notifyService.countUnread(tenantA, "u-bob"));
        assertEquals(1L, notifyService.countUnread(tenantB, "u-alice"));
    }

    /** 后续收件人写入失败时，消息和首位收件人都应回滚，重试可正常送达。 */
    @Test
    void invalidSecondRecipientRollsBackEntireDelivery() {
        var invalid = delivery(List.of("alice", "x".repeat(65)));
        assertThrows(DataIntegrityViolationException.class, () -> notifyService.persistAndDispatch(invalid));
        assertEquals(0L, notifyService.countUnread(tenantA, "alice"));
        verifyNoInteractions(redis, hub);

        // 相同业务事件应能再次投递，防止只回滚收件人却残留消息主体。
        notifyService.persistAndDispatch(delivery(List.of("alice")));
        assertEquals(1L, notifyService.countUnread(tenantA, "alice"));
        verify(redis).convertAndSend(eq(NotifyStreamConstants.PUSH_TOPIC), anyString());
    }

    /** 外层事务回滚时不得广播，提交后仅向去重后的收件人广播一次。 */
    @Test
    void dispatchOnlyAfterOuterCommit() {
        var command = delivery(List.of(" alice ", "alice", " "));
        transactions.executeWithoutResult(status -> {
            notifyService.persistAndDispatch(command);
            assertEquals(1L, notifyService.countUnread(tenantA, "alice"));
            verifyNoInteractions(redis, hub);
            status.setRollbackOnly();
        });
        assertEquals(0L, notifyService.countUnread(tenantA, "alice"));
        verifyNoInteractions(redis, hub);
        transactions.executeWithoutResult(status -> {
            notifyService.persistAndDispatch(command);
            verifyNoInteractions(redis, hub);
        });
        verify(redis).convertAndSend(eq(NotifyStreamConstants.PUSH_TOPIC), anyString());
        assertEquals(1L, notifyService.countUnread(tenantA, "alice"));
    }

    /**
     * 创建同一业务事件的投递命令。
     *
     * @param recipients 收件人列表
     * @return 投递命令
     */
    private NoticeSendCommand delivery(List<String> recipients) {
        return new NoticeSendCommand(tenantA, null, "delivery", null, null, null, "提醒", "正文",
                recipients, null, null, null, null, null, Map.of());
    }

    /** 仅清理本次测试的随机租户数据。 */
    private void cleanTestData() {
        jdbcTemplate.update("DELETE FROM notify_center.notify_recipient WHERE tenant_id IN (?, ?)", tenantA, tenantB);
        jdbcTemplate.update("DELETE FROM notify_center.notify_message WHERE tenant_id IN (?, ?)", tenantA, tenantB);
    }

    /** 组丢失重放时，同一流记录只入箱一次，内容相同的第二条记录仍须独立投递。 */
    @Test
    @EnabledIfSystemProperty(named = "cudx.redis.test.port", matches = "[0-9]+")
    void groupRecreationDeduplicatesOnlyTheSameRecord() {
        var factory = new LettuceConnectionFactory("127.0.0.1", Integer.getInteger("cudx.redis.test.port"));
        factory.afterPropertiesSet();
        var connection = new StringRedisTemplate(factory);
        var props = new NotifyTransportProperties();
        String key = "cudx:notify:test:" + UUID.randomUUID();
        props.setStreamKey(key);
        var mapper = new ObjectMapper();
        var worker = new NotifyStreamConsumer(connection, notifyService, mapper, props, "replay");
        var command = new NoticeSendCommand(tenantA, null, null, null, null, null, "提醒", "正文",
                List.of("alice"), null, null, null, null, null, null);
        var body = Map.of(NotifyStreamConstants.PAYLOAD_FIELD, mapper.writeValueAsString(command));
        var stream = connection.opsForStream();
        String group = NotifyStreamConstants.CONSUMER_GROUP;
        try {
            stream.add(key, body);
            worker.start();
            await().atMost(Duration.ofSeconds(8)).until(() -> notifyService.countUnread(tenantA, "alice") == 1
                    && stream.pending(key, group).getTotalPendingMessages() == 0);
            assertTrue(stream.destroyGroup(key, group));
            stream.add(key, body);
            // 独立事件作为进度标记，避免在重放完成前读取中间计数。
            stream.add(key, Map.of(NotifyStreamConstants.PAYLOAD_FIELD,
                    mapper.writeValueAsString(delivery(List.of("marker")))));
            await().atMost(Duration.ofSeconds(15)).until(() -> notifyService.countUnread(tenantA, "marker") == 1
                    && stream.pending(key, group).getTotalPendingMessages() == 0);
            assertEquals(2L, notifyService.countUnread(tenantA, "alice"));
        } finally {
            worker.stop();
            connection.delete(key);
            factory.destroy();
        }
    }
}
