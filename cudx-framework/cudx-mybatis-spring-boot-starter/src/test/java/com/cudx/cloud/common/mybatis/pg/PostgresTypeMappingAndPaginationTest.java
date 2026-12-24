package com.cudx.cloud.common.mybatis.pg;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.common.util.UuidV7Util;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PostgreSQL Testcontainers 集成测试：验证 JSONB/UUID/OffsetDateTime 类型映射以及分页排序插件在真实数据库上的行为。
 */
class PostgresTypeMappingAndPaginationTest extends PostgresTestcontainersSupport {

    private static final String TENANT = "tenant-pg-mapping";

    @Autowired
    private PgTestRecordMapper recordMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        TestTenantSwitch.disable();
        SqlCaptureTestInterceptor.clear();
        recordMapper.delete(new LambdaQueryWrapper<PgTestRecordEntity>()
                .eq(PgTestRecordEntity::getTenantId, TENANT));
    }

    @AfterEach
    void tearDown() {
        SqlCaptureTestInterceptor.clear();
    }

    @Test
    @DisplayName("PostgresJsonbTypeHandler 正确读写嵌套 JSONB、中文与 null，且底层支持原生 JSONB 操作符")
    void jsonbTypeHandler_roundTripsAndSupportsNativeJsonbOperators() {
        UUID idWithJson = UuidV7Util.nextId();
        UUID idWithNull = UuidV7Util.nextId();
        String jsonPayload = "{\"env\":\"sit\",\"tags\":[\"rag\",\"agent\"],\"meta\":{\"label\":\"中文标签\",\"score\":98.5}}";

        PgTestRecordEntity withJson = new PgTestRecordEntity();
        withJson.setId(idWithJson);
        withJson.setTenantId(TENANT);
        withJson.setCreatedBy("tester");
        withJson.setTitle("jsonb-row");
        withJson.setStatus("PENDING");
        withJson.setPriority(10);
        withJson.setRetryCount(0);
        withJson.setPayload(jsonPayload);
        recordMapper.insert(withJson);

        PgTestRecordEntity withNull = new PgTestRecordEntity();
        withNull.setId(idWithNull);
        withNull.setTenantId(TENANT);
        withNull.setCreatedBy("tester");
        withNull.setTitle("null-jsonb-row");
        withNull.setStatus("PENDING");
        withNull.setPriority(5);
        withNull.setRetryCount(0);
        withNull.setPayload(null);
        recordMapper.insert(withNull);

        PgTestRecordEntity loaded = recordMapper.selectById(idWithJson);
        assertNotNull(loaded);
        assertNotNull(loaded.getPayload());
        assertTrue(loaded.getPayload().contains("\"env\""));
        assertTrue(loaded.getPayload().contains("中文标签"));

        PgTestRecordEntity loadedNull = recordMapper.selectById(idWithNull);
        assertNotNull(loadedNull);
        assertNull(loadedNull.getPayload(), "NULL JSONB 列应正确回读为 null");

        List<PgTestRecordEntity> matched = recordMapper.selectByJsonbCondition(
                TENANT, "sit", "{\"tags\":[\"rag\"]}");
        assertEquals(1, matched.size(), "PostgreSQL 原生 ->> 与 @> 操作符应命中写入的 JSONB 行");
        assertEquals(idWithJson, matched.getFirst().getId());

        String pgType = jdbcTemplate.queryForObject(
                "SELECT jsonb_typeof(payload) FROM cudx_tc_suite.pg_test_record WHERE id = ?",
                String.class,
                idWithJson);
        assertEquals("object", pgType);
    }

    @Test
    @DisplayName("PostgresUuidTypeHandler 正确映射 UUIDv7 主键/组织列、IN 查询以及 PostgreSQL 18 原生 uuidv7() 默认值")
    void uuidTypeHandler_mapsJavaUuidAndNativePostgresUuidV7() {
        UUID org1 = UuidV7Util.nextId();
        UUID org2 = UuidV7Util.nextId();
        UUID id1 = UuidV7Util.nextId();
        UUID id2 = UuidV7Util.nextId();

        assertEquals(7, id1.version(), "UuidV7Util 生成的主键必须为 RFC 9562 Version 7");
        assertTrue(id1.toString().compareTo(id2.toString()) < 0, "同线程连续生成的 UUIDv7 必须时间有序递增");

        PgTestRecordEntity r1 = buildRecord(id1, org1, "uuid-row-1", 1);
        PgTestRecordEntity r2 = buildRecord(id2, org2, "uuid-row-2", 2);
        recordMapper.insert(r1);
        recordMapper.insert(r2);

        List<PgTestRecordEntity> inResult = recordMapper.selectList(new LambdaQueryWrapper<PgTestRecordEntity>()
                .eq(PgTestRecordEntity::getTenantId, TENANT)
                .in(PgTestRecordEntity::getOrgId, List.of(org1, org2))
                .orderByAsc(PgTestRecordEntity::getId));
        assertEquals(2, inResult.size());
        assertEquals(id1, inResult.get(0).getId());
        assertEquals(org1, inResult.get(0).getOrgId());
        assertEquals(id2, inResult.get(1).getId());
        assertEquals(org2, inResult.get(1).getOrgId());

        // 验证 PostgreSQL 18 原生 DEFAULT uuidv7() 生成的主键回读与会话东八区时区初始化
        UUID dbGeneratedId = jdbcTemplate.queryForObject(
                "INSERT INTO cudx_tc_suite.pg_test_record (tenant_id, created_by, title) VALUES (?, ?, ?) RETURNING id",
                UUID.class,
                TENANT, "pg-default", "db-uuidv7-row");
        assertNotNull(dbGeneratedId);
        assertEquals(7, dbGeneratedId.version(), "PostgreSQL 18 DEFAULT uuidv7() 必须生成 Version 7 UUID");

        PgTestRecordEntity loadedDbRow = recordMapper.selectById(dbGeneratedId);
        assertNotNull(loadedDbRow);
        assertEquals(dbGeneratedId, loadedDbRow.getId());
        assertNull(loadedDbRow.getOrgId());
        assertNotNull(loadedDbRow.getCreatedAt(), "TIMESTAMPTZ 应正确映射为 OffsetDateTime");

        String sessionTz = jdbcTemplate.queryForObject("SHOW TIME ZONE", String.class);
        assertEquals("Asia/Shanghai", sessionTz, "HikariCP 连接初始化应自动设置东八区时区");

        OffsetDateTime explicitTime = OffsetDateTime.of(2026, 6, 15, 10, 30, 0, 0, ZoneOffset.ofHours(8));
        r1.setUpdatedAt(explicitTime);
        recordMapper.updateById(r1);
        PgTestRecordEntity reloaded = recordMapper.selectById(id1);
        assertEquals(explicitTime.toInstant(), reloaded.getUpdatedAt().toInstant());
    }

    @Test
    @DisplayName("PaginationInnerInterceptor 正确执行 PostgreSQL 分页、总数统计、多列稳定排序与限量无总数查询")
    void paginationAndSorting_returnsAccuratePagesAndStableOrder() {
        // 写入 11 条具备相同/不同优先级的记录，验证多列组合排序与跨页稳定性
        int[] priorities = {30, 30, 30, 20, 20, 20, 20, 10, 10, 10, 5};
        for (int i = 0; i < priorities.length; i++) {
            UUID id = UuidV7Util.nextId();
            PgTestRecordEntity row = buildRecord(id, null, String.format("item-%02d", i), priorities[i]);
            recordMapper.insert(row);
        }

        SqlCaptureTestInterceptor.startCapture();
        List<PgTestRecordEntity> collected = new ArrayList<>();
        Set<UUID> seenIds = new HashSet<>();

        for (int pageNo = 1; pageNo <= 3; pageNo++) {
            Page<PgTestRecordEntity> page = recordMapper.selectPage(
                    new Page<>(pageNo, 4),
                    new LambdaQueryWrapper<PgTestRecordEntity>()
                            .eq(PgTestRecordEntity::getTenantId, TENANT)
                            .orderByDesc(PgTestRecordEntity::getPriority)
                            .orderByAsc(PgTestRecordEntity::getTitle)
                            .orderByAsc(PgTestRecordEntity::getId));

            assertEquals(11L, page.getTotal());
            assertEquals(3L, page.getPages());
            assertEquals(pageNo == 3 ? 3 : 4, page.getRecords().size());
            for (PgTestRecordEntity item : page.getRecords()) {
                assertTrue(seenIds.add(item.getId()), "跨页遍历绝不应出现重复记录");
                collected.add(item);
            }
        }

        assertEquals(11, collected.size());
        for (int i = 1; i < collected.size(); i++) {
            PgTestRecordEntity prev = collected.get(i - 1);
            PgTestRecordEntity curr = collected.get(i);
            assertTrue(prev.getPriority() >= curr.getPriority(), "应按 priority 降序排列");
            if (prev.getPriority().equals(curr.getPriority())) {
                assertTrue(prev.getTitle().compareTo(curr.getTitle()) <= 0, "同 priority 应按 title 升序排列");
            }
        }

        List<String> captured = SqlCaptureTestInterceptor.getCapturedSqls();
        assertTrue(captured.stream().anyMatch(sql -> sql.toUpperCase().contains("LIMIT")),
                "分页插件应生成 PostgreSQL LIMIT 子句");

        // 验证 searchCount = false 限量查询（CUDX 规范要求替代 .last("LIMIT n")）
        SqlCaptureTestInterceptor.startCapture();
        Page<PgTestRecordEntity> topThree = recordMapper.selectPage(
                new Page<>(1, 3, false),
                new LambdaQueryWrapper<PgTestRecordEntity>()
                        .eq(PgTestRecordEntity::getTenantId, TENANT)
                        .orderByDesc(PgTestRecordEntity::getPriority)
                        .orderByAsc(PgTestRecordEntity::getTitle));
        assertEquals(3, topThree.getRecords().size());
        assertEquals(0L, topThree.getTotal(), "searchCount=false 时不应执行 COUNT 查询");
        List<String> limitOnlySqls = SqlCaptureTestInterceptor.getCapturedSqls();
        assertEquals(1, limitOnlySqls.size(), "searchCount=false 应只下发 1 条带 LIMIT 的查询 SQL");
    }

    private PgTestRecordEntity buildRecord(UUID id, UUID orgId, String title, int priority) {
        PgTestRecordEntity entity = new PgTestRecordEntity();
        entity.setId(id);
        entity.setTenantId(TENANT);
        entity.setOrgId(orgId);
        entity.setCreatedBy("tester");
        entity.setTitle(title);
        entity.setStatus("PENDING");
        entity.setPriority(priority);
        entity.setRetryCount(0);
        return entity;
    }
}
