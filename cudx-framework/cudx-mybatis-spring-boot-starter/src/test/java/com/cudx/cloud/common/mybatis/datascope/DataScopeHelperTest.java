package com.cudx.cloud.common.mybatis.datascope;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DataScopeHelper} MyBatis-Plus 数据权限 SQL 条件注入单元测试。
 */
class DataScopeHelperTest {

    @TableName("demo_record")
    static class DemoEntity {
        @TableField("org_id")
        private UUID orgId;

        @TableField("created_by")
        private String createdBy;

        public UUID getOrgId() {
            return orgId;
        }

        public String getCreatedBy() {
            return createdBy;
        }
    }

    @BeforeAll
    static void initMybatisMeta() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, DemoEntity.class);
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("未认证上下文 Fail-Closed（1 = 0），管理员或 ALL 数据范围不注入额外组织/创建人过滤条件")
    void apply_failsClosedWhenUnauthenticatedAndSkipsAllScope() {
        LambdaQueryWrapper<DemoEntity> noUser = new LambdaQueryWrapper<>();
        DataScopeHelper.apply(noUser, DemoEntity::getOrgId, DemoEntity::getCreatedBy);
        assertTrue(noUser.getSqlSegment().contains("1 = 0"), "未认证必须 Fail-Closed: " + noUser.getSqlSegment());

        UserContextHolder.set(new UserContext(
                "u-admin", "admin", "default",
                Set.of("ADMIN"), Set.of(), true,
                UUID.randomUUID().toString(), "ROOT", DataScopeType.SELF, Set.of()
        ));
        LambdaQueryWrapper<DemoEntity> adminWrapper = new LambdaQueryWrapper<>();
        DataScopeHelper.apply(adminWrapper, DemoEntity::getOrgId, DemoEntity::getCreatedBy);
        assertEquals("", adminWrapper.getSqlSegment());
    }

    @Test
    @DisplayName("SELF 范围注入创建人等于当前用户且组织等于当前激活组织或为空的过滤条件")
    void apply_injectsSelfFilterWithOrgIsolation() {
        UUID activeOrg = UUID.randomUUID();
        UserContextHolder.set(new UserContext(
                "u-self", "bob", "default",
                Set.of("USER"), Set.of(), false,
                activeOrg.toString(), "DEPT_1", DataScopeType.SELF, Set.of(activeOrg.toString())
        ));

        LambdaQueryWrapper<DemoEntity> wrapper = new LambdaQueryWrapper<>();
        DataScopeHelper.apply(wrapper, DemoEntity::getOrgId, DemoEntity::getCreatedBy);

        String sql = wrapper.getSqlSegment();
        assertTrue(sql.contains("created_by ="), "应包含创建人过滤: " + sql);
        assertTrue(sql.contains("org_id =") && sql.contains("org_id IS NULL"), "应包含激活组织隔离: " + sql);
        assertTrue(wrapper.getParamNameValuePairs().containsValue("u-self"));
        assertTrue(wrapper.getParamNameValuePairs().containsValue("bob"));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(activeOrg));
    }

    @Test
    @DisplayName("SELF 范围缺少有效激活组织时，严格限定 org_id IS NULL，防止越权看到历史其他组织记录")
    void apply_restrictsSelfWithoutActiveOrgToNullOrgOnly() {
        UserContextHolder.set(new UserContext(
                "u-no-org", "charlie", "default",
                Set.of("USER"), Set.of(), false,
                null, null, DataScopeType.SELF, Set.of()
        ));

        LambdaQueryWrapper<DemoEntity> wrapper = new LambdaQueryWrapper<>();
        DataScopeHelper.apply(wrapper, DemoEntity::getOrgId, DemoEntity::getCreatedBy);

        String sql = wrapper.getSqlSegment();
        assertTrue(sql.contains("created_by ="), "应包含创建人过滤: " + sql);
        assertTrue(sql.contains("org_id IS NULL"), "无激活组织时必须限定 org_id IS NULL: " + sql);
        assertFalse(sql.contains("org_id ="), "无激活组织时不应拼接 org_id =: " + sql);
    }

    @Test
    @DisplayName("SELF 范围且表无创建人列时执行 Fail-Closed（注入 1 = 0）")
    void apply_failsClosedForSelfWithoutUserColumn() {
        UserContextHolder.set(new UserContext(
                "u-self", "bob", "default",
                Set.of("USER"), Set.of(), false,
                null, null, DataScopeType.SELF, Set.of()
        ));

        LambdaQueryWrapper<DemoEntity> wrapper = new LambdaQueryWrapper<>();
        DataScopeHelper.apply(wrapper, DemoEntity::getOrgId, null);

        assertTrue(wrapper.getSqlSegment().contains("1 = 0"));
    }

    @Test
    @DisplayName("ORG_AND_CHILD 范围注入组织集合 IN 过滤，并与详情校验对齐纳入本人空组织历史记录")
    void apply_injectsAllowedOrgIdsInClause() {
        UUID orgA = UUID.randomUUID();
        UUID orgB = UUID.randomUUID();
        UserContextHolder.set(new UserContext(
                "u-lead", "lead", "default",
                Set.of("DEPT_LEAD"), Set.of(), false,
                orgA.toString(), "DEPT_A", DataScopeType.ORG_AND_CHILD,
                Set.of(orgA.toString(), orgB.toString())
        ));

        LambdaQueryWrapper<DemoEntity> wrapper = new LambdaQueryWrapper<>();
        DataScopeHelper.apply(wrapper, DemoEntity::getOrgId, DemoEntity::getCreatedBy);

        String sql = wrapper.getSqlSegment();
        assertTrue(sql.contains("org_id IN"), "应包含组织 IN 过滤: " + sql);
        assertTrue(sql.contains("org_id IS NULL"), "应兼容本人空组织历史记录: " + sql);
        assertTrue(wrapper.getParamNameValuePairs().containsValue(orgA));
        assertTrue(wrapper.getParamNameValuePairs().containsValue(orgB));

        // 无创建人列时仅注入 org_id IN
        LambdaQueryWrapper<DemoEntity> orgOnlyWrapper = new LambdaQueryWrapper<>();
        DataScopeHelper.apply(orgOnlyWrapper, DemoEntity::getOrgId, null);
        assertTrue(orgOnlyWrapper.getSqlSegment().contains("org_id IN"));
        assertFalse(orgOnlyWrapper.getSqlSegment().contains("created_by"));
    }

    @Test
    @DisplayName("非 SELF 范围但允许组织集合为空时，有用户列回退本人，无用户列 Fail-Closed")
    void apply_handlesEmptyAllowedOrgsSafely() {
        UserContextHolder.set(new UserContext(
                "u-orphan", "orphan", "default",
                Set.of("DEPT_LEAD"), Set.of(), false,
                null, null, DataScopeType.CUSTOM, Set.of()
        ));

        LambdaQueryWrapper<DemoEntity> withUserCol = new LambdaQueryWrapper<>();
        DataScopeHelper.apply(withUserCol, DemoEntity::getOrgId, DemoEntity::getCreatedBy);
        assertTrue(withUserCol.getSqlSegment().contains("created_by ="));
        assertTrue(withUserCol.getParamNameValuePairs().containsValue("u-orphan"));

        LambdaQueryWrapper<DemoEntity> withoutUserCol = new LambdaQueryWrapper<>();
        DataScopeHelper.apply(withoutUserCol, DemoEntity::getOrgId, null);
        assertTrue(withoutUserCol.getSqlSegment().contains("1 = 0"));
    }
}
