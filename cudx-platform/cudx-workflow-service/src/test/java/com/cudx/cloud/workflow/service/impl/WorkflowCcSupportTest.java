package com.cudx.cloud.workflow.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.workflow.dto.WorkflowPageQuery;
import com.cudx.cloud.workflow.entity.WfCcRecordEntity;
import com.cudx.cloud.workflow.mapper.WfCcRecordMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link WorkflowCcSupport} 抄送分页查询与已读状态维护单元测试。
 */
@ExtendWith(MockitoExtension.class)
class WorkflowCcSupportTest {

    @Mock
    private WfCcRecordMapper ccRecordMapper;

    private WorkflowCcSupport support;

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), WfCcRecordEntity.class);
    }

    @BeforeEach
    void setUp() {
        support = new WorkflowCcSupport(ccRecordMapper);
    }

    @Test
    @DisplayName("抄送查询与已读更新必须强制绑定当前租户与当前抄送人 ID，防止越权读取或修改他人抄送")
    @SuppressWarnings("unchecked")
    void pageMyCcAndMarkRead_workAsExpected() {
        UserContext user = new UserContext(
                "user-1", "alice", "tenant-1",
                Set.of("USER"), Set.of(), false, null, null, DataScopeType.SELF, Set.of());

        WfCcRecordEntity cc = new WfCcRecordEntity();
        cc.setId(UUID.randomUUID());
        Page<WfCcRecordEntity> page = new Page<>(1, 20);
        page.setRecords(List.of(cc));
        page.setTotal(1L);
        when(ccRecordMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(page);

        PageResult<WfCcRecordEntity> res = support.pageMyCc(user, new WorkflowPageQuery("请假", null, 1, 20));
        assertEquals(1L, res.total());

        ArgumentCaptor<LambdaQueryWrapper<WfCcRecordEntity>> queryCaptor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(ccRecordMapper).selectPage(any(), queryCaptor.capture());
        queryCaptor.getValue().getSqlSegment();
        assertTrue(queryCaptor.getValue().getParamNameValuePairs().containsValue("tenant-1"),
                "抄送分页查询必须绑定当前租户 tenant-1");
        assertTrue(queryCaptor.getValue().getParamNameValuePairs().containsValue("user-1"),
                "抄送分页查询必须绑定当前用户 user-1");

        support.markCcRead(user, cc.getId());
        support.markAllCcRead(user);

        ArgumentCaptor<LambdaUpdateWrapper<WfCcRecordEntity>> updateCaptor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(ccRecordMapper, times(2)).update(updateCaptor.capture());
        for (LambdaUpdateWrapper<WfCcRecordEntity> uw : updateCaptor.getAllValues()) {
            uw.getSqlSegment();
            assertTrue(uw.getParamNameValuePairs().containsValue("tenant-1"),
                    "标记抄送已读必须绑定当前租户 tenant-1");
            assertTrue(uw.getParamNameValuePairs().containsValue("user-1"),
                    "标记抄送已读必须绑定当前用户 user-1，严禁越权更新他人抄送");
        }
        assertTrue(updateCaptor.getAllValues().get(0).getParamNameValuePairs().containsValue(cc.getId()),
                "单条标记已读必须限定目标记录 ID");
    }
}
