package com.cudx.cloud.audit.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.audit.entity.AuditAgentTraceEntity;
import com.cudx.cloud.audit.entity.AuditDataChangeEntity;
import com.cudx.cloud.audit.mapper.AuditAgentTraceMapper;
import com.cudx.cloud.audit.mapper.AuditDataChangeMapper;
import com.cudx.cloud.audit.service.AuditService;
import com.cudx.cloud.common.audit.AuditHashUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * {@link AuditHashChainSupport} 双链防篡改哈希计算与完整性校验单元测试。
 */
@ExtendWith(MockitoExtension.class)
class AuditHashChainSupportTest {

    @Mock
    private AuditDataChangeMapper dataChangeMapper;

    @Mock
    private AuditAgentTraceMapper agentTraceMapper;

    private AuditHashChainSupport support;

    @BeforeEach
    void setUp() {
        support = new AuditHashChainSupport(dataChangeMapper, agentTraceMapper);
    }

    @Test
    void latestHash_returnsGenesisWhenEmptyAndLatestWhenPresent() {
        when(dataChangeMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(new Page<>());
        when(agentTraceMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(new Page<>());
        assertEquals(AuditHashUtil.GENESIS_HASH, support.latestDataChangeHash());
        assertEquals(AuditHashUtil.GENESIS_HASH, support.latestAgentTraceHash());

        AuditDataChangeEntity dc = new AuditDataChangeEntity();
        dc.setRecordHash("hash-dc-1");
        Page<AuditDataChangeEntity> dcPage = new Page<>();
        dcPage.setRecords(List.of(dc));
        when(dataChangeMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(dcPage);
        assertEquals("hash-dc-1", support.latestDataChangeHash());

        AuditAgentTraceEntity at = new AuditAgentTraceEntity();
        at.setRecordHash("hash-at-1");
        Page<AuditAgentTraceEntity> atPage = new Page<>();
        atPage.setRecords(List.of(at));
        when(agentTraceMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(atPage);
        assertEquals("hash-at-1", support.latestAgentTraceHash());
    }

    @Test
    void verifyIntegrity_passesWhenBothChainsIntactAndCachesLatestResult() {
        assertNull(support.getLatestVerifyResult());

        AuditDataChangeEntity dc1 = dataChange(1L, AuditHashUtil.GENESIS_HASH, "alice");
        AuditDataChangeEntity dc2 = dataChange(2L, dc1.getRecordHash(), "bob");

        AuditAgentTraceEntity at1 = agentTrace(1L, AuditHashUtil.GENESIS_HASH, "LLM_CALL");
        AuditAgentTraceEntity at2 = agentTrace(2L, at1.getRecordHash(), "TOOL_CALL");

        when(dataChangeMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(pageOf(dc1, dc2));
        when(agentTraceMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(pageOf(at1, at2));

        AuditService.IntegrityVerifyResult res = support.verifyIntegrity();
        assertTrue(res.allIntact());
        assertTrue(res.dataChangeChain().intact());
        assertTrue(res.agentTraceChain().intact());
        assertEquals(2L, res.dataChangeChain().totalChecked());
        assertNotNull(support.getLatestVerifyResult());
        assertEquals(res, support.getLatestVerifyResult());
    }

    @Test
    void verifyIntegrity_detectsBrokenPrevHashAndTamperedContent() {
        AuditDataChangeEntity tampered = dataChange(1L, AuditHashUtil.GENESIS_HASH, "alice");
        tampered.setAfterData("{\"tampered\":true}");

        AuditAgentTraceEntity brokenPrev = agentTrace(1L, "wrong-prev-hash", "LLM_CALL");

        when(dataChangeMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(pageOf(tampered));
        when(agentTraceMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(pageOf(brokenPrev));

        AuditService.IntegrityVerifyResult res = support.verifyIntegrity();
        assertFalse(res.allIntact());
        assertFalse(res.dataChangeChain().intact());
        assertTrue(res.dataChangeChain().message().contains("疑似被篡改"));
        assertFalse(res.agentTraceChain().intact());
        assertTrue(res.agentTraceChain().message().contains("前驱哈希断链"));
    }

    @Test
    void verifyIntegrity_streamsAcrossMultipleBatchesWithoutOom() {
        java.util.List<AuditDataChangeEntity> firstBatch = new java.util.ArrayList<>(500);
        String prev = AuditHashUtil.GENESIS_HASH;
        for (long i = 1; i <= 500; i++) {
            AuditDataChangeEntity item = dataChange(i, prev, "user-" + i);
            firstBatch.add(item);
            prev = item.getRecordHash();
        }
        AuditDataChangeEntity secondBatchItem = dataChange(501L, prev, "user-501");

        Page<AuditDataChangeEntity> p1 = new Page<>();
        p1.setRecords(firstBatch);
        Page<AuditDataChangeEntity> p2 = pageOf(secondBatchItem);

        when(dataChangeMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(p1, p2);
        when(agentTraceMapper.selectPage(any(), any(LambdaQueryWrapper.class))).thenReturn(new Page<>());

        AuditService.IntegrityVerifyResult res = support.verifyIntegrity();
        assertTrue(res.allIntact());
        assertEquals(501L, res.dataChangeChain().totalChecked());
        assertEquals(0L, res.agentTraceChain().totalChecked());
    }

    @SafeVarargs
    private static <T> Page<T> pageOf(T... items) {
        Page<T> page = new Page<>();
        page.setRecords(List.of(items));
        return page;
    }

    private AuditDataChangeEntity dataChange(long seqNo, String prevHash, String actor) {
        AuditDataChangeEntity e = new AuditDataChangeEntity();
        e.setId(UUID.randomUUID());
        e.setSeqNo(seqNo);
        e.setTenantId("default");
        e.setBizModule("system");
        e.setBizTable("sys_user");
        e.setBizId("u-1");
        e.setAction("UPDATE");
        e.setActorType("USER");
        e.setActorName(actor);
        e.setTraceId("t-1");
        e.setBeforeData("{}");
        e.setAfterData("{\"ok\":true}");
        e.setPrevHash(prevHash);
        e.setRecordHash(support.computeDataChangeHash(e));
        return e;
    }

    private AuditAgentTraceEntity agentTrace(long seqNo, String prevHash, String stepType) {
        AuditAgentTraceEntity e = new AuditAgentTraceEntity();
        e.setId(UUID.randomUUID());
        e.setSeqNo(seqNo);
        e.setTenantId("default");
        e.setSessionId("s-1");
        e.setTurnId("turn-1");
        e.setStepId("step-" + seqNo);
        e.setStepType(stepType);
        e.setTraceId("t-1");
        e.setActorName("alice");
        e.setToolName("search");
        e.setModelName("qwen-max");
        e.setTotalTokens(100);
        e.setStatus("SUCCESS");
        e.setBlocked(false);
        e.setPrevHash(prevHash);
        e.setRecordHash(support.computeAgentTraceHash(e));
        return e;
    }
}
