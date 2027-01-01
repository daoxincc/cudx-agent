package com.cudx.cloud.file.pg;

import com.cudx.cloud.api.file.dto.FileObjectVO;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.file.config.MinioProperties;
import com.cudx.cloud.file.dto.FileQuery;
import com.cudx.cloud.file.entity.FileObjectEntity;
import com.cudx.cloud.file.entity.FileGcTaskEntity;
import org.springframework.test.util.ReflectionTestUtils;
import com.cudx.cloud.file.enums.FileGcTaskStatus;
import com.cudx.cloud.file.mapper.FileGcTaskMapper;
import com.cudx.cloud.file.service.impl.FileGcScheduler;
import com.cudx.cloud.file.service.FileStorageService;
import com.cudx.cloud.file.mapper.FileObjectMapper;
import com.cudx.cloud.file.service.impl.FileStorageServiceImpl;
import com.cudx.cloud.file.enums.FileErrorCode;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import java.time.Duration;
import io.minio.RemoveObjectArgs;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.aop.support.AopUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 文件存储服务真实 PostgreSQL 18 集成测试：
 * 1. 验证 {@link FileStorageServiceImpl#pageFiles(FileQuery)} 在双租户 + 双组织（{@code ORG} / {@code SELF}）下的真实 SQL 过滤；
 * 2. 验证公开端点访问 {@code PRIVATE} 文件必须拒绝，以及跨租户访问文件元数据必须拦截。
 */
@ExtendWith(FilePostgresEnvAvailableCondition.class)
@Import({FileGcScheduler.class, FileStorageServiceImpl.class, MinioProperties.class})
@SpringBootTest(
        classes = FilePgTestApplication.class,
        properties = {
                "spring.main.web-application-type=none",
                "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false"
        }
)
class FileServicePostgresIntegrationTest {

    private final String tenantA = "file-a-" + UUID.randomUUID();
    private final String tenantB = "file-b-" + UUID.randomUUID();

    private static final String EXTERNAL_URL = System.getProperty("cudx.pg.test.url", "");
    private static final String EXTERNAL_USER = System.getProperty("cudx.pg.test.username", "cudx");
    private static final String EXTERNAL_PASS = System.getProperty("cudx.pg.test.password", "cudx123456");

    private static PostgreSQLContainer pgContainer;

    @Autowired
    private FileObjectMapper fileObjectMapper;

    @MockitoBean(name = "minioPresignClient")
    private MinioClient presignClient;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private FileGcScheduler scheduler;

    @Autowired
    private FileGcTaskMapper tasks;

    @Autowired
    private TransactionTemplate transactions;

    @MockitoBean(name = "minioClient")
    private MinioClient storage;

    @MockitoBean
    private StringRedisTemplate tickets;

    private final UUID taskId = UuidV7Util.nextId();

    @Autowired
    private FileStorageService fileStorageService;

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
                        .withDatabaseName("cudx_file_pg_it")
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
                CREATE SCHEMA IF NOT EXISTS file_storage;

                CREATE TABLE IF NOT EXISTS file_storage.file_gc_task (
                    id UUID PRIMARY KEY DEFAULT uuidv7(),
                    bucket_name VARCHAR(128) NOT NULL,
                    object_key VARCHAR(512) NOT NULL,
                    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                    retry_count INT NOT NULL DEFAULT 0,
                    next_retry_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                    lease_owner VARCHAR(128),
                    lease_until TIMESTAMPTZ,
                    last_error TEXT,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
                );
                CREATE TABLE IF NOT EXISTS file_storage.file_object (
                    id             UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id      VARCHAR(64)  NOT NULL DEFAULT 'default',
                    org_id         UUID,
                    bucket_name    VARCHAR(128) NOT NULL,
                    object_key     VARCHAR(512) NOT NULL,
                    original_name  VARCHAR(255) NOT NULL,
                    extension      VARCHAR(32)  NOT NULL DEFAULT '',
                    content_type   VARCHAR(128) NOT NULL DEFAULT 'application/octet-stream',
                    size_bytes     BIGINT       NOT NULL DEFAULT 0,
                    sha256         VARCHAR(64),
                    biz_type       VARCHAR(64)  NOT NULL DEFAULT 'GENERAL',
                    access_level   VARCHAR(16)  NOT NULL DEFAULT 'PRIVATE',
                    upload_status  VARCHAR(16)  NOT NULL DEFAULT 'READY',
                    uploader_id    VARCHAR(64),
                    uploader_name  VARCHAR(128),
                    remark         TEXT,
                    deleted        BOOLEAN      NOT NULL DEFAULT FALSE,
                    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
                );

                CREATE UNIQUE INDEX IF NOT EXISTS uk_file_object_bucket_key
                    ON file_storage.file_object (bucket_name, object_key);

                CREATE TABLE IF NOT EXISTS file_storage.file_biz_relation (
                    id          UUID         PRIMARY KEY DEFAULT uuidv7(),
                    tenant_id   VARCHAR(64)  NOT NULL DEFAULT 'default',
                    file_id     UUID         NOT NULL,
                    biz_type    VARCHAR(64)  NOT NULL,
                    biz_id      VARCHAR(128) NOT NULL,
                    biz_field   VARCHAR(64)  NOT NULL DEFAULT 'DEFAULT',
                    sort_order  INT          NOT NULL DEFAULT 0,
                    created_by  VARCHAR(64),
                    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
                    UNIQUE (tenant_id, biz_type, biz_id, biz_field, file_id)
                );
                """;
        try (Connection conn = DriverManager.getConnection(url, username, password);
             Statement stmt = conn.createStatement()) {
            stmt.execute(ddl);
        } catch (SQLException ex) {
            throw new IllegalStateException("初始化文件存储测试表结构失败", ex);
        }
    }

    @BeforeEach
    void setUp() {
        UserContextHolder.clear();
        assertTrue(AopUtils.isAopProxy(fileStorageService));
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        cleanTestData();
    }

    @Test
    @DisplayName("真实 DB：pageFiles 在双租户 + 双组织（ORG / SELF）下严格执行真实 SQL 数据权限隔离")
    void pageFiles_enforcesTenantAndOrgAndSelfDataScope() {
        UUID orgA = UuidV7Util.nextId();
        UUID orgB = UuidV7Util.nextId();

        UUID fOrgAAlice = insertFile(tenantA, orgA, "u-alice", false);
        UUID fOrgABob = insertFile(tenantA, orgA, "u-bob", false);
        insertFile(tenantA, orgA, "u-alice", true); // 软删文件不应出现
        insertFile(tenantA, orgB, "u-charlie", false);
        insertFile(tenantB, orgA, "u-alice", false);

        // ORG 范围管理员（仅可见 orgA）：看到租户 A + orgA 未删除的 2 条
        UserContextHolder.set(new UserContext(
                "u-mgr-a", "mgr_a", tenantA,
                Set.of("ORG_ADMIN"), Set.of("file:object:list"), false,
                orgA.toString(), "ORG_A", DataScopeType.ORG, Set.of(orgA.toString())
        ));
        FileQuery query = new FileQuery();
        query.setPage(1);
        query.setPageSize(20);

        PageResult<FileObjectVO> orgPage = fileStorageService.pageFiles(query);
        assertEquals(2L, orgPage.total());
        assertEquals(Set.of(fOrgAAlice, fOrgABob),
                orgPage.records().stream().map(FileObjectVO::id).collect(java.util.stream.Collectors.toSet()));

        // SELF 用户 alice（激活 orgA）：只看到本人上传的 1 条
        UserContextHolder.set(new UserContext(
                "u-alice", "alice", tenantA,
                Set.of("USER"), Set.of("file:object:list"), false,
                orgA.toString(), "ORG_A", DataScopeType.SELF, Set.of(orgA.toString())
        ));
        PageResult<FileObjectVO> selfPage = fileStorageService.pageFiles(query);
        assertEquals(1L, selfPage.total());
        assertEquals(fOrgAAlice, selfPage.records().get(0).id());
    }

    @Test
    @DisplayName("真实 DB：公开下载接口拒绝 PRIVATE 文件，跨租户查询文件详情必须拦截")
    void publicEndpointBlocksPrivateFileAndCrossTenantAccessDenied() {
        UUID orgA = UuidV7Util.nextId();
        UUID privateFileId = insertFile(tenantA, orgA, "u-alice", false);

        // 公开端点访问 PRIVATE 文件必须返回 404（同时防止存在性探测）
        BusinessException pubEx = assertThrows(BusinessException.class,
                () -> fileStorageService.downloadPublicStream(privateFileId));
        assertEquals(404, pubEx.getCode());
        assertEquals(FileErrorCode.PUBLIC_FILE_NOT_FOUND.messageCode(), pubEx.getMessageCode());

        // 租户 B 管理员尝试获取租户 A 文件元数据必须被拒绝（404）
        UserContextHolder.set(new UserContext(
                "u-admin-b", "admin_b", tenantB,
                Set.of("ADMIN"), Set.of("file:object:read"), true,
                null, null, DataScopeType.ALL, Set.of()
        ));
        BusinessException crossTenantEx = assertThrows(BusinessException.class,
                () -> fileStorageService.getFile(privateFileId));
        assertEquals(404, crossTenantEx.getCode());
        assertEquals(FileErrorCode.FILE_NOT_FOUND_OR_NO_ACCESS.messageCode(), crossTenantEx.getMessageCode());
        verifyNoInteractions(storage, tickets);
    }

    /**
     * 创建私有文件。
     * @param tenantId 租户编号
     * @param orgId 组织编号
     * @param uploaderId 上传者
     * @param deleted 删除标记
     * @return 文件编号
     */
    private UUID insertFile(String tenantId, UUID orgId, String uploaderId, boolean deleted) {
        UUID id = UuidV7Util.nextId();
        FileObjectEntity e = new FileObjectEntity();
        e.setId(id);
        e.setTenantId(tenantId);
        e.setOrgId(orgId);
        e.setBucketName("cudx-files");
        e.setObjectKey("it/" + tenantId + "/" + id + ".txt");
        e.setOriginalName("doc-" + id.toString().substring(0, 6) + ".txt");
        e.setExtension("txt");
        e.setContentType("text/plain");
        e.setSizeBytes(128L);
        e.setSha256("sha-" + id);
        e.setBizType("GENERAL");
        e.setAccessLevel("PRIVATE");
        e.setUploadStatus("READY");
        e.setUploaderId(uploaderId);
        e.setUploaderName(uploaderId);
        e.setDeleted(deleted);
        e.setCreatedAt(OffsetDateTime.now());
        e.setUpdatedAt(OffsetDateTime.now());
        fileObjectMapper.insert(e);
        return id;
    }

    /** 仅清理本用例创建的数据。 */
    private void cleanTestData() {
        jdbcTemplate.update("DELETE FROM file_storage.file_gc_task WHERE id = ? OR object_key LIKE ?", taskId, "it/" + tenantA + "/%");
        jdbcTemplate.update("DELETE FROM file_storage.file_biz_relation WHERE tenant_id IN (?, ?)", tenantA, tenantB);
        jdbcTemplate.update("DELETE FROM file_storage.file_object WHERE tenant_id IN (?, ?)", tenantA, tenantB);
    }

    /**
     * 创建仅供当前测试使用的回收任务。
     *
     * @param retries 已重试次数
     */
    private void enqueue(int retries) {
        jdbcTemplate.update("""
                INSERT INTO file_storage.file_gc_task (id, bucket_name, object_key, retry_count)
                VALUES (?, 'gc-test', ?, ?)
                """, taskId, taskId.toString(), retries);
    }

    /** 从真实删除入口验证物理删除前已提交认领，完成后重复回调不再删除。 */
    @Test
    void gcAfterCommitPersistsCompletion() throws Exception {
        UUID id = insertFile(tenantA, UuidV7Util.nextId(), "u-alice", false);
        String key = fileObjectMapper.selectById(id).getObjectKey();
        UserContextHolder.set(new UserContext("u-alice", "alice", tenantA, Set.of(), Set.of(), true,
                null, null, DataScopeType.ALL, Set.of()));
        TransactionTemplate observer = new TransactionTemplate(transactions.getTransactionManager());
        observer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        // 独立连接在远程删除前必须能看到已提交的认领。
        doAnswer(call -> {
            RemoveObjectArgs args = call.getArgument(0);
            assertEquals(key, args.object());
            String state = observer.execute(status -> jdbcTemplate.queryForObject(
                    "SELECT status FROM file_storage.file_gc_task WHERE object_key = ?", String.class, key));
            assertEquals(FileGcTaskStatus.PROCESSING.name(), state);
            return null;
        }).when(storage).removeObject(any(RemoveObjectArgs.class));

        fileStorageService.deleteFile(id);
        UUID gcId = jdbcTemplate.queryForObject("SELECT id FROM file_storage.file_gc_task WHERE object_key = ?",
                UUID.class, key);
        assertEquals(FileGcTaskStatus.DONE.name(), tasks.selectById(gcId).getStatus());
        scheduler.tryExecuteImmediately(gcId);
        verify(storage).removeObject(any(RemoveObjectArgs.class));
    }

    /** 首次失败进入退避，重复回调不能绕过下次重试时间。 */
    @Test
    void gcHonorsBackoff() throws Exception {
        enqueue(0);
        doThrow(new IllegalStateException("模拟删除失败")).when(storage).removeObject(any(RemoveObjectArgs.class));
        var before = OffsetDateTime.now();
        scheduler.tryExecuteImmediately(taskId);
        scheduler.tryExecuteImmediately(taskId);
        var task = tasks.selectById(taskId);
        assertEquals(FileGcTaskStatus.PENDING.name(), task.getStatus());
        assertEquals(1, task.getRetryCount());
        assertTrue(task.getNextRetryAt().isAfter(before));
        assertNull(task.getLeaseUntil());
        verify(storage).removeObject(any(RemoveObjectArgs.class));
    }

    /** 超过重试上限后任务进入终态并释放租约。 */
    @Test
    void gcStopsAfterLastAttempt() throws Exception {
        enqueue(7);
        doThrow(new IllegalStateException("模拟删除失败")).when(storage).removeObject(any(RemoveObjectArgs.class));
        scheduler.tryExecuteImmediately(taskId);
        var task = tasks.selectById(taskId);
        assertEquals(FileGcTaskStatus.FAILED.name(), task.getStatus());
        assertEquals(8, task.getRetryCount());
        assertNull(task.getLeaseUntil());
    }

    /** 已被其他工作节点认领的任务不得再次执行。 */
    @Test
    void gcSkipsOwnedTask() {
        enqueue(0);
        jdbcTemplate.update("""
                UPDATE file_storage.file_gc_task SET status = 'PROCESSING', lease_owner = 'other',
                lease_until = now() + interval '1 minute' WHERE id = ?
                """, taskId);
        scheduler.tryExecuteImmediately(taskId);
        assertEquals("other", tasks.selectById(taskId).getLeaseOwner());
        verifyNoInteractions(storage);
    }

    /** 任务执行前出现新引用时只结束任务，保留物理文件。 */
    @Test
    void gcKeepsReferencedObject() {
        var id = insertFile(tenantA, UuidV7Util.nextId(), "u-alice", false);
        var file = fileObjectMapper.selectById(id);
        enqueue(0);
        jdbcTemplate.update("UPDATE file_storage.file_gc_task SET bucket_name = ?, object_key = ? WHERE id = ?",
                file.getBucketName(), file.getObjectKey(), taskId);
        scheduler.tryExecuteImmediately(taskId);
        assertEquals(FileGcTaskStatus.DONE.name(), tasks.selectById(taskId).getStatus());
        verifyNoInteractions(storage);
    }

    /** 删除事务回滚时保留文件且不得触发物理回收。 */
    @Test
    void rollbackDoesNotStartGc() {
        UUID id = insertFile(tenantA, UuidV7Util.nextId(), "u-alice", false);
        UserContextHolder.set(new UserContext("u-alice", "alice", tenantA, Set.of(), Set.of(), true,
                null, null, DataScopeType.ALL, Set.of()));
        transactions.executeWithoutResult(status -> {
            fileStorageService.deleteFile(id);
            status.setRollbackOnly();
        });
        assertEquals(id, fileStorageService.getFile(id).id());
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM file_storage.file_gc_task WHERE object_key = ?", Integer.class,
                fileObjectMapper.selectById(id).getObjectKey()));
        verifyNoInteractions(storage);
    }

    /** 在另一连接持有行锁时跳过任务，释放后下轮才允许执行。 */
    @Test
    void sweepSkipsLockedTask() throws Exception {
        enqueue(0);
        transactions.executeWithoutResult(status -> {
            jdbcTemplate.queryForObject("SELECT id FROM file_storage.file_gc_task WHERE id = ? FOR UPDATE",
                    UUID.class, taskId);
            scheduler.sweepDueTasks();
            verifyNoInteractions(storage);
        });
        scheduler.sweepDueTasks();
        assertEquals(FileGcTaskStatus.DONE.name(), tasks.selectById(taskId).getStatus());
        verify(storage).removeObject(any(RemoveObjectArgs.class));
    }

    /** 模拟批次积压，过期后同一实例重新认领，旧快照不得继续删除或覆盖新租约。 */
    @Test
    void expiredBatchCannotExecuteAfterReclaim() throws Exception {
        enqueue(0);
        ReflectionTestUtils.invokeMethod(scheduler, "claimBatch");
        FileGcTaskEntity stale = tasks.selectById(taskId);
        assertEquals(FileGcTaskStatus.PROCESSING.name(), stale.getStatus());
        jdbcTemplate.update("UPDATE file_storage.file_gc_task SET lease_until = now() - interval '1 minute' WHERE id = ?",
                taskId);
        ReflectionTestUtils.invokeMethod(scheduler, "claimBatch");
        FileGcTaskEntity current = tasks.selectById(taskId);
        assertTrue(current.getLeaseUntil().isAfter(OffsetDateTime.now()));
        ReflectionTestUtils.invokeMethod(scheduler, "executeClaimedTask", stale);
        verifyNoInteractions(storage);
        assertEquals(FileGcTaskStatus.PROCESSING.name(), tasks.selectById(taskId).getStatus());
        ReflectionTestUtils.invokeMethod(scheduler, "markTaskRetryOrFailed", stale, "旧批次失败");
        assertEquals(FileGcTaskStatus.PROCESSING.name(), tasks.selectById(taskId).getStatus());
        assertEquals(0, tasks.selectById(taskId).getRetryCount());
        ReflectionTestUtils.invokeMethod(scheduler, "executeClaimedTask", current);
        assertEquals(FileGcTaskStatus.DONE.name(), tasks.selectById(taskId).getStatus());
        verify(storage).removeObject(any(RemoveObjectArgs.class));
    }

    /** 验证分享链接签发、匿名下载及文件删除后的立即失效。 */
    @Test
    void sharePrivateFileUntilDeleted() throws Exception {
        UUID id = insertFile(tenantA, UuidV7Util.nextId(), "u-alice", false);
        FileObjectEntity file = fileObjectMapper.selectById(id);
        UserContextHolder.set(new UserContext("u-alice", "alice", tenantA, Set.of(), Set.of(), true,
                null, null, DataScopeType.ALL, Set.of()));
        ValueOperations<String, String> values = mock();
        when(tickets.opsForValue()).thenReturn(values);
        var link = fileStorageService.createShareLink(id, 1);
        assertEquals(60, link.expirySeconds());
        assertTrue(link.shareUrl().startsWith("/api/v1/files/share/"));
        String ticket = link.shareUrl().substring("/api/v1/files/share/".length());
        String key = "cudx:file:share:" + ticket;
        String payload = tenantA + ":" + id;
        verify(values).set(key, payload, Duration.ofSeconds(60));
        when(values.get(key)).thenReturn(payload);
        UserContextHolder.clear();
        GetObjectResponse stream = mock();
        when(storage.getObject(argThat((GetObjectArgs args) -> file.getBucketName().equals(args.bucket())
                && file.getObjectKey().equals(args.object())))).thenReturn(stream);
        var download = fileStorageService.downloadSharedStream(ticket);
        assertEquals(stream, download.inputStream());
        assertEquals(file.getOriginalName(), download.originalName());
        verify(storage).getObject(any(GetObjectArgs.class));

        jdbcTemplate.update("UPDATE file_storage.file_object SET deleted = TRUE WHERE id = ?", id);
        assertShareError(ticket, FileErrorCode.FILE_NOT_FOUND_OR_DELETED);
        verifyNoMoreInteractions(storage);
    }

    /** 校验无效、过期、损坏和错租户凭据均无法读取对象。 */
    @Test
    void rejectInvalidTickets() {
        assertShareError("bad", FileErrorCode.SHARE_LINK_INVALID);
        verifyNoInteractions(tickets);
        ValueOperations<String, String> values = mock();
        when(tickets.opsForValue()).thenReturn(values);
        String missing = UUID.randomUUID().toString();
        assertShareError(missing, FileErrorCode.SHARE_LINK_NOT_FOUND);
        verify(values).get("cudx:file:share:" + missing);
        String invalid = UUID.randomUUID().toString();
        when(values.get("cudx:file:share:" + invalid)).thenReturn(tenantA + ":bad-id");
        assertShareError(invalid, FileErrorCode.SHARE_LINK_INVALID);
        String other = UUID.randomUUID().toString();
        UUID id = insertFile(tenantA, UuidV7Util.nextId(), "u-alice", false);
        when(values.get("cudx:file:share:" + other)).thenReturn(tenantB + ":" + id);
        assertShareError(other, FileErrorCode.FILE_NOT_FOUND_OR_DELETED);
        verifyNoInteractions(storage);
    }

    /** 凭据服务读写失败时拒绝分享和下载。 */
    @Test
    void rejectShareWhenTicketStoreFails() {
        UUID id = insertFile(tenantA, UuidV7Util.nextId(), "u-alice", false);
        UserContextHolder.set(new UserContext("u-alice", "alice", tenantA, Set.of(), Set.of(), true,
                null, null, DataScopeType.ALL, Set.of()));
        when(tickets.opsForValue()).thenThrow(new IllegalStateException("模拟凭据服务故障"));
        BusinessException denied = assertThrows(BusinessException.class,
                () -> fileStorageService.createShareLink(id, 600));
        assertEquals(FileErrorCode.SHARE_SERVICE_UNAVAILABLE.messageCode(), denied.getMessageCode());
        assertShareError(UUID.randomUUID().toString(), FileErrorCode.SHARE_SERVICE_UNAVAILABLE);
        verifyNoInteractions(storage);
    }

    /**
     * 核验分享下载失败的业务语义。
     * @param ticket 分享凭据
     * @param expected 预期错误码
     */
    private void assertShareError(String ticket, FileErrorCode expected) {
        BusinessException error = assertThrows(BusinessException.class,
                () -> fileStorageService.downloadSharedStream(ticket));
        assertEquals(expected.messageCode(), error.getMessageCode());
    }

    /** 声明大小合规但实际文件超限时，禁止激活或覆盖原大小。 */
    @Test
    void confirmChecksActualSize() throws Exception {
        UUID id = pendingUpload();
        StatObjectResponse stat = mock();
        when(stat.size()).thenReturn(Long.MAX_VALUE);
        when(storage.statObject(any(StatObjectArgs.class))).thenReturn(stat);
        BusinessException denied = assertThrows(BusinessException.class, () -> fileStorageService.confirmPresignedUpload(id));
        assertEquals(FileErrorCode.FILE_SIZE_EXCEEDED.messageCode(), denied.getMessageCode());
        FileObjectEntity original = fileObjectMapper.selectById(id);
        assertEquals("UPLOADING", original.getUploadStatus());
        assertEquals(128L, original.getSizeBytes());
    }

    /** 确认期间另一事务已删除文件，迟到的确认不得恢复文件。 */
    @Test
    void confirmDoesNotRestoreDeletedFile() throws Exception {
        UUID id = pendingUpload();
        TransactionTemplate concurrent = new TransactionTemplate(transactions.getTransactionManager());
        concurrent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        when(storage.statObject(any(StatObjectArgs.class))).thenAnswer(call -> {
            concurrent.executeWithoutResult(status -> jdbcTemplate.update(
                    "UPDATE file_storage.file_object SET deleted = TRUE WHERE id = ?", id));
            StatObjectResponse stat = mock();
            when(stat.size()).thenReturn(256L);
            return stat;
        });
        BusinessException denied = assertThrows(BusinessException.class, () -> fileStorageService.confirmPresignedUpload(id));
        assertEquals(FileErrorCode.FILE_NOT_FOUND_OR_NO_ACCESS.messageCode(), denied.getMessageCode());
        assertTrue(fileObjectMapper.selectById(id).getDeleted());
    }

    /** 真实更新只激活一次，重复确认不再次查询存储。 */
    @Test
    void confirmReadyIsIdempotent() throws Exception {
        UUID id = pendingUpload();
        StatObjectResponse stat = mock();
        when(stat.size()).thenReturn(256L);
        when(stat.contentType()).thenReturn("text/plain");
        when(storage.statObject(any(StatObjectArgs.class))).thenReturn(stat);
        assertEquals("READY", fileStorageService.confirmPresignedUpload(id).uploadStatus());
        assertEquals(256L, fileStorageService.confirmPresignedUpload(id).sizeBytes());
        verify(storage).statObject(any(StatObjectArgs.class));
    }

    /**
     * 准备当前租户待确认的私有上传。
     * @return 文件编号
     */
    private UUID pendingUpload() {
        UserContextHolder.set(new UserContext("u-alice", "alice", tenantA, Set.of(), Set.of(), true,
                null, null, DataScopeType.ALL, Set.of()));
        UUID id = insertFile(tenantA, UuidV7Util.nextId(), "u-alice", false);
        jdbcTemplate.update("UPDATE file_storage.file_object SET upload_status = 'UPLOADING' WHERE id = ?", id);
        return id;
    }
}
