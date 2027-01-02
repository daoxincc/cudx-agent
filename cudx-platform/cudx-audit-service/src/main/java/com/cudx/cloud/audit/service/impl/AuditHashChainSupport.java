package com.cudx.cloud.audit.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cudx.cloud.audit.entity.AuditAgentTraceEntity;
import com.cudx.cloud.audit.entity.AuditDataChangeEntity;
import com.cudx.cloud.audit.mapper.AuditAgentTraceMapper;
import com.cudx.cloud.audit.mapper.AuditDataChangeMapper;
import com.cudx.cloud.audit.service.AuditService;
import com.cudx.cloud.common.audit.AuditHashUtil;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 审计防篡改哈希链协作者：负责数据变更与 Agent 轨迹双链哈希计算、链头读取与游标分批流式完整性校验。
 */
@Component
public class AuditHashChainSupport {

    private static final int VERIFY_BATCH_SIZE = 500;

    private final AuditDataChangeMapper dataChangeMapper;
    private final AuditAgentTraceMapper agentTraceMapper;
    private final AtomicReference<AuditService.IntegrityVerifyResult> latestVerifyResult = new AtomicReference<>();

    /**
     * 构造方法，注入数据变更与 Agent 轨迹 Mapper。
     *
     * @param dataChangeMapper 数据变更审计 Mapper
     * @param agentTraceMapper Agent 审计轨迹 Mapper
     */
    public AuditHashChainSupport(
            AuditDataChangeMapper dataChangeMapper,
            AuditAgentTraceMapper agentTraceMapper
    ) {
        this.dataChangeMapper = dataChangeMapper;
        this.agentTraceMapper = agentTraceMapper;
    }

    /**
     * 执行数据变更链与 Agent 轨迹链的防篡改哈希完整性校验，并刷新最近一次校验结果快照。
     *
     * @return 双链校验汇总结果
     */
    public AuditService.IntegrityVerifyResult verifyIntegrity() {
        AuditService.IntegrityChainReport dcReport = verifyDataChangeChain();
        AuditService.IntegrityChainReport atReport = verifyAgentTraceChain();
        AuditService.IntegrityVerifyResult result = new AuditService.IntegrityVerifyResult(
                dcReport.intact() && atReport.intact(),
                OffsetDateTime.now(),
                dcReport,
                atReport
        );
        latestVerifyResult.set(result);
        return result;
    }

    /**
     * 获取最近一次防篡改哈希链完整性校验结果快照。
     *
     * @return 最近一次校验结果，尚未校验过时返回 {@code null}
     */
    public AuditService.IntegrityVerifyResult getLatestVerifyResult() {
        return latestVerifyResult.get();
    }

    /**
     * 获取数据变更审计表最新一条记录的哈希值；无记录时返回创世哈希。
     *
     * @return 最新记录哈希或创世哈希
     */
    public String latestDataChangeHash() {
        Page<AuditDataChangeEntity> page = dataChangeMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<AuditDataChangeEntity>().orderByDesc(AuditDataChangeEntity::getSeqNo)
        );
        return page.getRecords().isEmpty() ? AuditHashUtil.GENESIS_HASH : page.getRecords().get(0).getRecordHash();
    }

    /**
     * 获取 Agent 审计轨迹表最新一条记录的哈希值；无记录时返回创世哈希。
     *
     * @return 最新记录哈希或创世哈希
     */
    public String latestAgentTraceHash() {
        Page<AuditAgentTraceEntity> page = agentTraceMapper.selectPage(
                new Page<>(1, 1, false),
                new LambdaQueryWrapper<AuditAgentTraceEntity>().orderByDesc(AuditAgentTraceEntity::getSeqNo)
        );
        return page.getRecords().isEmpty() ? AuditHashUtil.GENESIS_HASH : page.getRecords().get(0).getRecordHash();
    }

    /**
     * 计算数据变更审计记录的链式 SHA-256 哈希。
     *
     * @param e 数据变更审计实体
     * @return 计算得到的记录哈希
     */
    public String computeDataChangeHash(AuditDataChangeEntity e) {
        return AuditHashUtil.computeChainHash(
                e.getPrevHash(),
                String.valueOf(e.getId()),
                e.getTenantId(),
                e.getBizModule(),
                e.getBizTable(),
                e.getBizId(),
                e.getAction(),
                e.getActorType(),
                e.getActorName(),
                e.getTraceId(),
                e.getBeforeData(),
                e.getAfterData()
        );
    }

    /**
     * 计算 Agent 审计轨迹记录的链式 SHA-256 哈希。
     *
     * @param e Agent 审计轨迹实体
     * @return 计算得到的记录哈希
     */
    public String computeAgentTraceHash(AuditAgentTraceEntity e) {
        return AuditHashUtil.computeChainHash(
                e.getPrevHash(),
                String.valueOf(e.getId()),
                e.getTenantId(),
                e.getSessionId(),
                e.getTurnId(),
                e.getStepId(),
                e.getStepType(),
                e.getTraceId(),
                e.getActorName(),
                e.getToolName(),
                e.getModelName(),
                String.valueOf(e.getTotalTokens()),
                e.getStatus(),
                String.valueOf(e.getBlocked())
        );
    }

    /**
     * 按序列号游标分批流式校验数据变更审计表的哈希链完整性，避免全表加载导致内存溢出。
     *
     * @return 数据变更链校验报告
     */
    private AuditService.IntegrityChainReport verifyDataChangeChain() {
        // 从创世哈希出发按 seqNo 游标分批升序验链：恒定批次内存占用，先核对前驱链指针连续性，再重算哈希检测内容篡改
        String expectedPrev = AuditHashUtil.GENESIS_HASH;
        long totalChecked = 0L;
        Long lastSeqNo = null;
        while (true) {
            LambdaQueryWrapper<AuditDataChangeEntity> wrapper = new LambdaQueryWrapper<AuditDataChangeEntity>()
                    .gt(lastSeqNo != null, AuditDataChangeEntity::getSeqNo, lastSeqNo)
                    .orderByAsc(AuditDataChangeEntity::getSeqNo);
            Page<AuditDataChangeEntity> page = dataChangeMapper.selectPage(
                    new Page<>(1, VERIFY_BATCH_SIZE, false), wrapper);
            List<AuditDataChangeEntity> batch = page != null && page.getRecords() != null ? page.getRecords() : List.of();
            if (batch.isEmpty()) {
                break;
            }
            for (AuditDataChangeEntity item : batch) {
                totalChecked++;
                if (!Objects.equals(expectedPrev, item.getPrevHash())) {
                    return new AuditService.IntegrityChainReport("audit_data_change", totalChecked, false,
                            item.getId(), item.getSeqNo(), "前驱哈希断链，疑似存在记录缺失或篡改");
                }
                String recomputed = computeDataChangeHash(item);
                if (!Objects.equals(recomputed, item.getRecordHash())) {
                    return new AuditService.IntegrityChainReport("audit_data_change", totalChecked, false,
                            item.getId(), item.getSeqNo(), "当前记录哈希不匹配，数据内容疑似被篡改");
                }
                expectedPrev = item.getRecordHash();
                lastSeqNo = item.getSeqNo();
            }
            if (batch.size() < VERIFY_BATCH_SIZE) {
                break;
            }
        }
        return new AuditService.IntegrityChainReport("audit_data_change", totalChecked, true, null, null, "哈希链完整无篡改");
    }

    /**
     * 按序列号游标分批流式校验 Agent 审计轨迹表的哈希链完整性，避免全表加载导致内存溢出。
     *
     * @return Agent 轨迹链校验报告
     */
    private AuditService.IntegrityChainReport verifyAgentTraceChain() {
        // 从创世哈希出发按 seqNo 游标分批升序验链：恒定批次内存占用，先核对前驱链指针连续性，再重算哈希检测内容篡改
        String expectedPrev = AuditHashUtil.GENESIS_HASH;
        long totalChecked = 0L;
        Long lastSeqNo = null;
        while (true) {
            LambdaQueryWrapper<AuditAgentTraceEntity> wrapper = new LambdaQueryWrapper<AuditAgentTraceEntity>()
                    .gt(lastSeqNo != null, AuditAgentTraceEntity::getSeqNo, lastSeqNo)
                    .orderByAsc(AuditAgentTraceEntity::getSeqNo);
            Page<AuditAgentTraceEntity> page = agentTraceMapper.selectPage(
                    new Page<>(1, VERIFY_BATCH_SIZE, false), wrapper);
            List<AuditAgentTraceEntity> batch = page != null && page.getRecords() != null ? page.getRecords() : List.of();
            if (batch.isEmpty()) {
                break;
            }
            for (AuditAgentTraceEntity item : batch) {
                totalChecked++;
                if (!Objects.equals(expectedPrev, item.getPrevHash())) {
                    return new AuditService.IntegrityChainReport("audit_agent_trace", totalChecked, false,
                            item.getId(), item.getSeqNo(), "前驱哈希断链，疑似存在记录缺失或篡改");
                }
                String recomputed = computeAgentTraceHash(item);
                if (!Objects.equals(recomputed, item.getRecordHash())) {
                    return new AuditService.IntegrityChainReport("audit_agent_trace", totalChecked, false,
                            item.getId(), item.getSeqNo(), "当前记录哈希不匹配，数据内容疑似被篡改");
                }
                expectedPrev = item.getRecordHash();
                lastSeqNo = item.getSeqNo();
            }
            if (batch.size() < VERIFY_BATCH_SIZE) {
                break;
            }
        }
        return new AuditService.IntegrityChainReport("audit_agent_trace", totalChecked, true, null, null, "哈希链完整无篡改");
    }
}
