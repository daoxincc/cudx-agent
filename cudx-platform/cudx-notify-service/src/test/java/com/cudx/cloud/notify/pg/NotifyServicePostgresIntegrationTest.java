package com.cudx.cloud.notify.pg;

import com.cudx.cloud.api.notify.dto.NoticeInboxItemVO;
import com.cudx.cloud.api.notify.dto.NoticeSendCommand;
import com.cudx.cloud.api.notify.enums.NoticeCategory;
import com.cudx.cloud.api.notify.enums.NoticeChannel;
import com.cudx.cloud.api.notify.enums.NoticeLevel;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.notify.dto.NoticeInboxQuery;
import com.cudx.cloud.notify.mapper.NotifyMessageMapper;
import com.cudx.cloud.notify.mapper.NotifyRecipientMapper;
import com.cudx.cloud.notify.push.NotifySseHub;
import com.cudx.cloud.notify.service.impl.NotifyServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/**
 * 通知中心真实 PostgreSQL 18 集成测试：
 * 1. 验证 {@code biz_event_id} 幂等落库（重复投递返回同一消息 ID 且不重复写库）；
 * 2. 验证 {@code pageInbox} / {@code countUnread} / {@code markRead} / {@code deleteRecipient} 在双租户 + 双用户下的行级隔离。
 */
@ExtendWith(NotifyPostgresEnvAvailableCondition.class)
@SpringBootTest(
        classes = NotifyPgTestApplication.class,
        properties = {
                "spring.main.web-application-type=none",
                "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false"
        }
)
class NotifyServicePostgresIntegrationTest {

    private static final String TENANT_A = "tc_notify_pg_a";
    private static final String TENANT_B = "tc_notify_pg_b";

    private static final String EXTERNAL_URL = System.getProperty("cudx.pg.test.url", "");
    private static final String EXTERNAL_USER = System.getProperty("cudx.pg.test.username", "cudx");
    private static final String EXTERNAL_PASS = System.getProperty("cudx.pg.test.password", "cudx123456");

    private static PostgreSQLContainer pgContainer;

    @Autowired
    private NotifyMessageMapper messageMapper;

    @Autowired
    private NotifyRecipientMapper recipientMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private NotifyServiceImpl notifyService;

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
        cleanTestData();
        notifyService = new NotifyServiceImpl(
                messageMapper,
                recipientMapper,
                mock(StringRedisTemplate.class),
                mock(NotifySseHub.class),
                new ObjectMapper()
        );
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
                TENANT_A, null, bizEventId,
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
                TENANT_B, null, bizEventId,
                NoticeCategory.SYSTEM, NoticeLevel.WARNING, NoticeChannel.INBOX,
                "租户B公告", "独立租户消息", List.of("u-alice"),
                "SYSTEM", "2001", null,
                "sys", "系统", Map.of()
        );
        notifyService.persistAndDispatch(cmdB);

        assertEquals(1L, notifyService.countUnread(TENANT_A, "u-alice"));
        assertEquals(1L, notifyService.countUnread(TENANT_A, "u-bob"));
        assertEquals(1L, notifyService.countUnread(TENANT_B, "u-alice"));

        // 租户 A 的 alice 查询收件箱并标记已读，绝不影响 bob 与租户 B 的 alice
        PageResult<NoticeInboxItemVO> aliceInbox = notifyService.pageInbox(TENANT_A, "u-alice", new NoticeInboxQuery());
        assertEquals(1L, aliceInbox.total());
        UUID aliceRecipientId = aliceInbox.records().get(0).recipientRecordId();

        // bob 越权尝试用 alice 的 recipientId 标记已读或删除，必须无效
        notifyService.markRead(TENANT_A, "u-bob", aliceRecipientId);
        notifyService.deleteRecipient(TENANT_A, "u-bob", aliceRecipientId);
        assertEquals(1L, notifyService.countUnread(TENANT_A, "u-alice"), "bob 越权操作绝不能改变 alice 的未读状态");

        // alice 本人标记已读后仅自身归零
        notifyService.markRead(TENANT_A, "u-alice", aliceRecipientId);
        assertEquals(0L, notifyService.countUnread(TENANT_A, "u-alice"));
        assertEquals(1L, notifyService.countUnread(TENANT_A, "u-bob"));
        assertEquals(1L, notifyService.countUnread(TENANT_B, "u-alice"));
    }

    private void cleanTestData() {
        jdbcTemplate.update("DELETE FROM notify_center.notify_recipient WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
        jdbcTemplate.update("DELETE FROM notify_center.notify_message WHERE tenant_id IN (?, ?)", TENANT_A, TENANT_B);
    }
}
