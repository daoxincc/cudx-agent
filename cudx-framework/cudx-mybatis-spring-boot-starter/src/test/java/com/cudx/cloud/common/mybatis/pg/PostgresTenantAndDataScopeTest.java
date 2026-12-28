package com.cudx.cloud.common.mybatis.pg;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.common.mybatis.datascope.DataScopeHelper;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PostgreSQL Testcontainers 集成测试：验证多租户 SQL 自动条件改写与 {@link DataScopeHelper} 数据权限隔离在真实数据库中的执行结果。
 */
class PostgresTenantAndDataScopeTest extends PostgresTestcontainersSupport {

    private static final String TENANT_A = "tenant-pg-a";
    private static final String TENANT_B = "tenant-pg-b";

    @Autowired
    private PgTestRecordMapper recordMapper;

    private UUID orgA1;
    private UUID orgA2;
    private UUID orgB1;
    private UUID recAOrg1AliceId;
    private UUID recANullOrgAliceId;

    @BeforeEach
    void setUp() {
        TestTenantSwitch.disable();
        UserContextHolder.clear();
        SqlCaptureTestInterceptor.clear();
        recordMapper.delete(new LambdaQueryWrapper<PgTestRecordEntity>()
                .in(PgTestRecordEntity::getTenantId, List.of(TENANT_A, TENANT_B)));

        orgA1 = UuidV7Util.nextId();
        orgA2 = UuidV7Util.nextId();
        orgB1 = UuidV7Util.nextId();

        recAOrg1AliceId = insertRecord(TENANT_A, orgA1, "alice", "A-Org1-Alice", "PENDING");
        insertRecord(TENANT_A, orgA1, "bob", "A-Org1-Bob", "DONE");
        insertRecord(TENANT_A, orgA2, "charlie", "A-Org2-Charlie", "PENDING");
        recANullOrgAliceId = insertRecord(TENANT_A, null, "alice", "A-NullOrg-Alice", "PENDING");
        insertRecord(TENANT_B, orgB1, "alice", "B-Org1-Alice", "PENDING");
        insertRecord(TENANT_B, null, "alice", "B-NullOrg-Alice", "DONE");
    }

    @AfterEach
    void tearDown() {
        TestTenantSwitch.disable();
        UserContextHolder.clear();
        SqlCaptureTestInterceptor.clear();
    }

    @Test
    @DisplayName("多租户拦截器在包含 OR 条件的查询与更新中正确注入 tenant_id 过滤且隔离租户 B")
    void tenantInterceptor_rewritesSelectAndUpdateWithParenthesizedPredicate() {
        UserContextHolder.set(new UserContext(
                "alice", "alice", TENANT_A,
                Set.of("ADMIN"), Set.of(), true,
                orgA1.toString(), "ORG_A1", DataScopeType.ALL, Set.of(orgA1.toString(), orgA2.toString())
        ));
        TestTenantSwitch.enable();
        SqlCaptureTestInterceptor.startCapture();

        List<PgTestRecordEntity> results = recordMapper.selectList(new LambdaQueryWrapper<PgTestRecordEntity>()
                .eq(PgTestRecordEntity::getStatus, "PENDING")
                .or()
                .eq(PgTestRecordEntity::getStatus, "DONE"));

        assertEquals(4, results.size(), "带 OR 条件时仍只能返回 tenant-pg-a 的 4 条记录，绝不穿透到 tenant-pg-b");
        assertTrue(results.stream().allMatch(r -> TENANT_A.equals(r.getTenantId())));

        List<String> captured = SqlCaptureTestInterceptor.getCapturedSqls();
        assertFalse(captured.isEmpty(), "应捕获到实际下发至 PostgreSQL 的 SQL");
        String selectSql = captured.getFirst();
        assertTrue(selectSql.contains("tenant_id = '" + TENANT_A + "'"), "SQL 必须包含租户条件: " + selectSql);

        int updated = recordMapper.update(new LambdaUpdateWrapper<PgTestRecordEntity>()
                .eq(PgTestRecordEntity::getCreatedBy, "alice")
                .set(PgTestRecordEntity::getStatus, "CLAIMED"));
        assertEquals(2, updated, "跨租户同名用户 alice 的更新只能影响 tenant-pg-a 的 2 条记录");

        TestTenantSwitch.disable();
        List<PgTestRecordEntity> tenantBRecords = recordMapper.selectList(new LambdaQueryWrapper<PgTestRecordEntity>()
                .eq(PgTestRecordEntity::getTenantId, TENANT_B));
        assertEquals(2, tenantBRecords.size());
        assertTrue(tenantBRecords.stream().noneMatch(r -> "CLAIMED".equals(r.getStatus())),
                "租户 B 的数据绝不能被租户 A 的更新语句修改");
    }

    @Test
    @DisplayName("DataScopeHelper 在 ORG_AND_CHILD 范围下按允许组织集合精确过滤且与租户条件联动")
    void dataScope_orgAndChildFiltersOnlyAllowedOrgsWithinTenant() {
        UserContextHolder.set(new UserContext(
                "lead-a", "lead-a", TENANT_A,
                Set.of("DEPT_LEAD"), Set.of(), false,
                orgA1.toString(), "ORG_A1", DataScopeType.ORG_AND_CHILD, Set.of(orgA1.toString())
        ));
        TestTenantSwitch.enable();
        SqlCaptureTestInterceptor.startCapture();

        LambdaQueryWrapper<PgTestRecordEntity> wrapper = new LambdaQueryWrapper<>();
        DataScopeHelper.apply(wrapper, PgTestRecordEntity::getOrgId, PgTestRecordEntity::getCreatedBy);
        List<PgTestRecordEntity> list = recordMapper.selectList(wrapper);

        assertEquals(2, list.size(), "仅允许访问 orgA1 下的 2 条记录");
        assertTrue(list.stream().allMatch(r -> TENANT_A.equals(r.getTenantId()) && orgA1.equals(r.getOrgId())));

        String sql = SqlCaptureTestInterceptor.getCapturedSqls().getFirst();
        assertTrue(sql.contains("org_id IN"), "应注入 org_id IN 过滤: " + sql);
        assertTrue(sql.contains("tenant_id = '" + TENANT_A + "'"), "应同时保留租户条件: " + sql);
    }

    @Test
    @DisplayName("DataScopeHelper 在 SELF 范围下精确隔离其他组织本人记录、他人记录与跨租户记录，并验证激活组织缺失及 ID/用户名双归属")
    void dataScope_selfScopeIsolatesOtherUsersAndOtherTenantsEvenWithNullOrg() {
        // 仅在本用例内插入“同租户、同创建人 alice、其他组织 orgA2”的记录，用于独立检出组织过滤缺失
        UUID recAOrg2AliceId = insertRecord(TENANT_A, orgA2, "alice", "A-Org2-Alice", "PENDING");

        // 1. 激活 orgA1：精确返回 orgA1 本人记录 + 空组织本人记录，排除 orgA2 本人、orgA1 他人及租户 B 同名记录
        UserContextHolder.set(new UserContext(
                "alice", "alice", TENANT_A,
                Set.of("USER"), Set.of(), false,
                orgA1.toString(), "ORG_A1", DataScopeType.SELF, Set.of(orgA1.toString())
        ));
        TestTenantSwitch.enable();

        LambdaQueryWrapper<PgTestRecordEntity> wrapper = new LambdaQueryWrapper<>();
        DataScopeHelper.apply(wrapper, PgTestRecordEntity::getOrgId, PgTestRecordEntity::getCreatedBy);
        List<PgTestRecordEntity> list = recordMapper.selectList(wrapper);

        Set<UUID> matchedIds = list.stream().map(PgTestRecordEntity::getId).collect(java.util.stream.Collectors.toSet());
        assertEquals(Set.of(recAOrg1AliceId, recANullOrgAliceId), matchedIds,
                "激活 orgA1 时仅应返回 orgA1 本人记录与空组织本人历史记录，必须排除 orgA2 本人记录");
        assertFalse(matchedIds.contains(recAOrg2AliceId));

        // 2. 激活组织缺失（activeOrgId = null）：仅返回本租户空组织本人记录
        UserContextHolder.set(new UserContext(
                "alice", "alice", TENANT_A,
                Set.of("USER"), Set.of(), false,
                null, null, DataScopeType.SELF, Set.of()
        ));
        LambdaQueryWrapper<PgTestRecordEntity> noActiveOrgWrapper = new LambdaQueryWrapper<>();
        DataScopeHelper.apply(noActiveOrgWrapper, PgTestRecordEntity::getOrgId, PgTestRecordEntity::getCreatedBy);
        Set<UUID> noActiveOrgIds = recordMapper.selectList(noActiveOrgWrapper).stream()
                .map(PgTestRecordEntity::getId)
                .collect(java.util.stream.Collectors.toSet());
        assertEquals(Set.of(recANullOrgAliceId), noActiveOrgIds,
                "激活组织缺失时仅应返回本租户 org_id IS NULL 的本人记录");

        // 3. userId 与 username 不同时：验证新记录按 ID 归属、历史用户名记录兼容，且 AND/OR 分组不逃逸组织与租户隔离
        TestTenantSwitch.disable();
        String daveUserId = UuidV7Util.nextId().toString();
        UUID daveOrg1ById = insertRecord(TENANT_A, orgA1, daveUserId, "A-Org1-Dave-ById", "PENDING");
        UUID daveOrg1ByUsername = insertRecord(TENANT_A, orgA1, "dave", "A-Org1-Dave-ByUsername", "PENDING");
        UUID daveNullOrgByUsername = insertRecord(TENANT_A, null, "dave", "A-NullOrg-Dave-ByUsername", "PENDING");
        UUID daveOrg2ById = insertRecord(TENANT_A, orgA2, daveUserId, "A-Org2-Dave-ById", "PENDING");
        UUID daveOrg2ByUsername = insertRecord(TENANT_A, orgA2, "dave", "A-Org2-Dave-ByUsername", "PENDING");
        insertRecord(TENANT_B, orgB1, daveUserId, "B-Org1-Dave-ById", "PENDING");
        insertRecord(TENANT_B, null, "dave", "B-NullOrg-Dave-ByUsername", "PENDING");

        UserContextHolder.set(new UserContext(
                daveUserId, "dave", TENANT_A,
                Set.of("USER"), Set.of(), false,
                orgA1.toString(), "ORG_A1", DataScopeType.SELF, Set.of(orgA1.toString())
        ));
        TestTenantSwitch.enable();

        LambdaQueryWrapper<PgTestRecordEntity> idAndUsernameWrapper = new LambdaQueryWrapper<>();
        DataScopeHelper.apply(idAndUsernameWrapper, PgTestRecordEntity::getOrgId, PgTestRecordEntity::getCreatedBy);
        Set<UUID> daveMatchedIds = recordMapper.selectList(idAndUsernameWrapper).stream()
                .map(PgTestRecordEntity::getId)
                .collect(java.util.stream.Collectors.toSet());
        assertEquals(Set.of(daveOrg1ById, daveOrg1ByUsername, daveNullOrgByUsername), daveMatchedIds,
                "应同时匹配 orgA1 的 userId 新记录、username 历史记录及空组织历史记录，并排除 orgA2 及其他租户记录");
        assertFalse(daveMatchedIds.contains(daveOrg2ById));
        assertFalse(daveMatchedIds.contains(daveOrg2ByUsername));
    }

    @Test
    @DisplayName("DataScopeHelper 在 SELF 且表无创建人列时执行 Fail-Closed（1 = 0），真实库查询返回空集")
    void dataScope_failClosedReturnsEmptyResultOnRealPostgres() {
        UserContextHolder.set(new UserContext(
                "alice", "alice", TENANT_A,
                Set.of("USER"), Set.of(), false,
                orgA1.toString(), "ORG_A1", DataScopeType.SELF, Set.of(orgA1.toString())
        ));
        SqlCaptureTestInterceptor.startCapture();

        LambdaQueryWrapper<PgTestRecordEntity> wrapper = new LambdaQueryWrapper<PgTestRecordEntity>()
                .eq(PgTestRecordEntity::getTenantId, TENANT_A);
        DataScopeHelper.apply(wrapper, PgTestRecordEntity::getOrgId, null);

        List<PgTestRecordEntity> list = recordMapper.selectList(wrapper);
        assertTrue(list.isEmpty(), "无创建人列的 SELF 查询必须 Fail-Closed 返回空列表");
        String sql = SqlCaptureTestInterceptor.getCapturedSqls().getFirst();
        assertNotNull(sql);
        assertTrue(sql.contains("1 = 0"), "真实下发 SQL 应包含 1 = 0 阻断条件: " + sql);
    }

    private UUID insertRecord(String tenantId, UUID orgId, String createdBy, String title, String status) {
        PgTestRecordEntity entity = new PgTestRecordEntity();
        UUID id = UuidV7Util.nextId();
        entity.setId(id);
        entity.setTenantId(tenantId);
        entity.setOrgId(orgId);
        entity.setCreatedBy(createdBy);
        entity.setTitle(title);
        entity.setStatus(status);
        entity.setPriority(1);
        entity.setRetryCount(0);
        recordMapper.insert(entity);
        return id;
    }
}
