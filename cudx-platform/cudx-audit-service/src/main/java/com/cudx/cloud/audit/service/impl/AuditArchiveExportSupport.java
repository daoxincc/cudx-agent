package com.cudx.cloud.audit.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.audit.entity.AuditAgentTraceEntity;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import com.cudx.cloud.audit.entity.AuditDataChangeEntity;
import com.cudx.cloud.audit.entity.AuditLoginLogEntity;
import com.cudx.cloud.audit.mapper.AuditAgentTraceMapper;
import com.cudx.cloud.audit.mapper.AuditArchiveLogMapper;
import com.cudx.cloud.audit.mapper.AuditDataChangeMapper;
import com.cudx.cloud.audit.mapper.AuditLoginLogMapper;
import com.cudx.cloud.audit.service.AuditService;
import com.cudx.cloud.common.audit.AuditHashUtil;
import com.cudx.cloud.common.audit.AuditStatus;
import com.cudx.cloud.common.util.UuidV7Util;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 审计冷热分离归档与带水印合规导出协作者。
 */
@Slf4j
@Component
public class AuditArchiveExportSupport {

    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final AuditDataChangeMapper dataChangeMapper;
    private final AuditAgentTraceMapper agentTraceMapper;
    private final AuditLoginLogMapper loginLogMapper;
    private final AuditArchiveLogMapper archiveLogMapper;
    private final ObjectMapper objectMapper;

    @Value("${cudx.audit.hot-retention-days:90}")
    private int hotRetentionDays;

    @Value("${cudx.audit.archive-dir:./data/audit-archives}")
    private String archiveDir;

    /**
     * 构造方法，注入数据变更、Agent 轨迹、登录日志、归档日志 Mapper 与 JSON 序列化器。
     *
     * @param dataChangeMapper 数据变更审计 Mapper
     * @param agentTraceMapper Agent 审计轨迹 Mapper
     * @param loginLogMapper   登录审计日志 Mapper
     * @param archiveLogMapper 归档日志 Mapper
     * @param objectMapper     JSON 序列化器
     */
    public AuditArchiveExportSupport(
            AuditDataChangeMapper dataChangeMapper,
            AuditAgentTraceMapper agentTraceMapper,
            AuditLoginLogMapper loginLogMapper,
            AuditArchiveLogMapper archiveLogMapper,
            ObjectMapper objectMapper
    ) {
        this.dataChangeMapper = dataChangeMapper;
        this.agentTraceMapper = agentTraceMapper;
        this.loginLogMapper = loginLogMapper;
        this.archiveLogMapper = archiveLogMapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 合规导出审计分类枚举。
     */
    public enum ExportCategory {
        /** 数据变更审计 */
        DATA_CHANGE,
        /** Agent 审计轨迹 */
        AGENT_TRACE,
        /** 登录审计日志 */
        LOGIN_LOG
    }

    /**
     * 审计冷热分离归档作业上下文。
     */
    private record ArchiveJob(
            String auditType,
            OffsetDateTime cutoff,
            List<?> records,
            String triggeredBy,
            Runnable markArchived
    ) {}

    /**
     * 带水印合规导出上下文。
     *
     * @param prefix   文件名前缀
     * @param format   导出格式（json / csv）
     * @param exporter 导出人
     * @param rows     待导出记录列表
     * @param category 审计导出分类
     */
    public record ExportContext(
            String prefix,
            String format,
            String exporter,
            List<?> rows,
            ExportCategory category
    ) {}

    /**
     * 返回当前配置的热数据保留天数。
     *
     * @return 热数据保留天数
     */
    public int getHotRetentionDays() {
        return hotRetentionDays;
    }

    /**
     * 查询所有冷热分离归档历史记录。
     *
     * @return 按创建时间倒序排列的归档日志列表
     */
    public List<AuditArchiveLogEntity> listArchiveLogs() {
        return archiveLogMapper.selectList(
                new LambdaQueryWrapper<AuditArchiveLogEntity>().orderByDesc(AuditArchiveLogEntity::getCreatedAt)
        );
    }

    /**
     * 执行冷热分离归档，分别归档超过热数据保留期的数据变更记录与 Agent 轨迹记录。
     *
     * @param retentionDays 热数据保留天数（为空或非正数时使用默认配置）
     * @param triggeredBy   触发人或调度任务标识
     * @return 本次生成的归档日志列表
     */
    @Transactional(rollbackFor = Exception.class)
    public List<AuditArchiveLogEntity> runArchive(Integer retentionDays, String triggeredBy) {
        int days = (retentionDays != null && retentionDays > 0) ? retentionDays : hotRetentionDays;
        OffsetDateTime cutoff = OffsetDateTime.now().minusDays(days);
        String operator = (triggeredBy != null && !triggeredBy.isBlank()) ? triggeredBy.trim() : "system";
        List<AuditArchiveLogEntity> logs = new ArrayList<>();
        logs.add(archiveDataChangesBefore(cutoff, operator));
        logs.add(archiveAgentTracesBefore(cutoff, operator));
        logs.add(archiveLoginLogsBefore(cutoff, operator));
        return logs;
    }

    /**
     * 根据导出格式构造带合规水印与 SHA-256 校验和的导出文件（支持 JSON 与带 BOM 的 CSV）。
     *
     * @param ctx 导出上下文
     * @return 导出文件载荷
     */
    public AuditService.ExportPayload buildWatermarkedExport(ExportContext ctx) {
        String prefix = ctx.prefix();
        String format = ctx.format();
        String exporter = ctx.exporter();
        List<?> rows = ctx.rows();
        ExportCategory category = ctx.category();
        String safeExporter = (exporter != null && !exporter.isBlank()) ? exporter.trim() : "unknown";
        OffsetDateTime exportedAt = OffsetDateTime.now();
        String ts = FILE_TS.format(exportedAt);
        boolean isJson = "json".equalsIgnoreCase(format);

        if (isJson) {
            Map<String, Object> envelope = new LinkedHashMap<>();
            Map<String, Object> watermark = new LinkedHashMap<>();
            watermark.put("platform", "CUDX Agent Audit Center");
            watermark.put("exportedBy", safeExporter);
            watermark.put("exportedAt", exportedAt.toString());
            watermark.put("recordCount", rows.size());
            watermark.put("notice", "CONFIDENTIAL - INTERNAL COMPLIANCE AUDIT ONLY");
            String bodyJson = toJson(rows);
            watermark.put("contentSha256", AuditHashUtil.sha256Hex(bodyJson != null ? bodyJson : "[]"));
            envelope.put("watermark", watermark);
            envelope.put("records", rows);
            byte[] bytes = toPrettyJson(envelope).getBytes(StandardCharsets.UTF_8);
            return new AuditService.ExportPayload(prefix + "-" + ts + ".json", "application/json;charset=UTF-8", bytes);
        }

        // CSV with UTF-8 BOM + 合规水印头
        StringBuilder csv = new StringBuilder();
        csv.append('\uFEFF');
        csv.append("# CUDX AUDIT COMPLIANCE EXPORT | EXPORTED_BY=").append(safeExporter)
                .append(" | EXPORTED_AT=").append(exportedAt)
                .append(" | RECORDS=").append(rows.size())
                .append(" | CONFIDENTIAL\r\n");

        if (category == ExportCategory.DATA_CHANGE) {
            csv.append("SeqNo,CreatedAt,BizModule,BizTable,BizId,Action,ActorType,ActorName,TraceId,ClientIp,Reason,RecordHash\r\n");
            for (Object obj : rows) {
                AuditService.DataChangeView r = (AuditService.DataChangeView) obj;
                csv.append(csvCell(r.seqNo())).append(',')
                        .append(csvCell(r.createdAt())).append(',')
                        .append(csvCell(r.bizModule())).append(',')
                        .append(csvCell(r.bizTable())).append(',')
                        .append(csvCell(r.bizId())).append(',')
                        .append(csvCell(r.action())).append(',')
                        .append(csvCell(r.actorType())).append(',')
                        .append(csvCell(r.actorName())).append(',')
                        .append(csvCell(r.traceId())).append(',')
                        .append(csvCell(r.clientIp())).append(',')
                        .append(csvCell(r.reason())).append(',')
                        .append(csvCell(r.recordHash())).append("\r\n");
            }
        } else if (category == ExportCategory.AGENT_TRACE) {
            csv.append("SeqNo,CreatedAt,SessionId,TurnId,StepType,ActorName,ModelName,ToolName,RiskLevel,TotalTokens,EstimatedCost,LatencyMs,Status,Blocked,TraceId,RecordHash\r\n");
            for (Object obj : rows) {
                AuditService.AgentTraceView r = (AuditService.AgentTraceView) obj;
                csv.append(csvCell(r.seqNo())).append(',')
                        .append(csvCell(r.createdAt())).append(',')
                        .append(csvCell(r.sessionId())).append(',')
                        .append(csvCell(r.turnId())).append(',')
                        .append(csvCell(r.stepType())).append(',')
                        .append(csvCell(r.actorName())).append(',')
                        .append(csvCell(r.modelName())).append(',')
                        .append(csvCell(r.toolName())).append(',')
                        .append(csvCell(r.riskLevel())).append(',')
                        .append(csvCell(r.totalTokens())).append(',')
                        .append(csvCell(r.estimatedCost())).append(',')
                        .append(csvCell(r.latencyMs())).append(',')
                        .append(csvCell(r.status())).append(',')
                        .append(csvCell(r.blocked())).append(',')
                        .append(csvCell(r.traceId())).append(',')
                        .append(csvCell(r.recordHash())).append("\r\n");
            }
        } else {
            csv.append("CreatedAt,Username,UserId,EventType,LoginMethod,Status,ClientIp,Os,Browser,ClientId,FailureReason,TraceId\r\n");
            for (Object obj : rows) {
                AuditService.LoginLogView r = (AuditService.LoginLogView) obj;
                csv.append(csvCell(r.createdAt())).append(',')
                        .append(csvCell(r.username())).append(',')
                        .append(csvCell(r.userId())).append(',')
                        .append(csvCell(r.eventType())).append(',')
                        .append(csvCell(r.loginMethod())).append(',')
                        .append(csvCell(r.status())).append(',')
                        .append(csvCell(r.clientIp())).append(',')
                        .append(csvCell(r.os())).append(',')
                        .append(csvCell(r.browser())).append(',')
                        .append(csvCell(r.clientId())).append(',')
                        .append(csvCell(r.failureReason())).append(',')
                        .append(csvCell(r.traceId())).append("\r\n");
            }
        }
        String digest = AuditHashUtil.sha256Hex(csv.toString());
        csv.append("# SHA256_CHECKSUM=").append(digest).append("\r\n");
        return new AuditService.ExportPayload(
                prefix + "-" + ts + ".csv",
                "text/csv;charset=UTF-8",
                csv.toString().getBytes(StandardCharsets.UTF_8)
        );
    }

    /**
     * 归档指定截止时间之前的未归档数据变更审计记录。
     */
    private AuditArchiveLogEntity archiveDataChangesBefore(OffsetDateTime cutoff, String triggeredBy) {
        List<AuditDataChangeEntity> candidates = dataChangeMapper.selectList(
                new LambdaQueryWrapper<AuditDataChangeEntity>()
                        .eq(AuditDataChangeEntity::getArchived, false)
                        .lt(AuditDataChangeEntity::getCreatedAt, cutoff)
                        .orderByAsc(AuditDataChangeEntity::getSeqNo)
        );
        return writeArchiveFile(new ArchiveJob("DATA_CHANGE", cutoff, candidates, triggeredBy, () -> {
            if (!candidates.isEmpty()) {
                List<UUID> ids = candidates.stream().map(AuditDataChangeEntity::getId).toList();
                dataChangeMapper.update(new LambdaUpdateWrapper<AuditDataChangeEntity>()
                        .in(AuditDataChangeEntity::getId, ids)
                        .set(AuditDataChangeEntity::getArchived, true));
            }
        }));
    }

    /**
     * 归档指定截止时间之前的未归档 Agent 审计轨迹记录。
     */
    private AuditArchiveLogEntity archiveAgentTracesBefore(OffsetDateTime cutoff, String triggeredBy) {
        List<AuditAgentTraceEntity> candidates = agentTraceMapper.selectList(
                new LambdaQueryWrapper<AuditAgentTraceEntity>()
                        .eq(AuditAgentTraceEntity::getArchived, false)
                        .lt(AuditAgentTraceEntity::getCreatedAt, cutoff)
                        .orderByAsc(AuditAgentTraceEntity::getSeqNo)
        );
        return writeArchiveFile(new ArchiveJob("AGENT_TRACE", cutoff, candidates, triggeredBy, () -> {
            if (!candidates.isEmpty()) {
                List<UUID> ids = candidates.stream().map(AuditAgentTraceEntity::getId).toList();
                agentTraceMapper.update(new LambdaUpdateWrapper<AuditAgentTraceEntity>()
                        .in(AuditAgentTraceEntity::getId, ids)
                        .set(AuditAgentTraceEntity::getArchived, true));
            }
        }));
    }

    /**
     * 归档指定截止时间之前的未归档登录审计日志记录。
     */
    private AuditArchiveLogEntity archiveLoginLogsBefore(OffsetDateTime cutoff, String triggeredBy) {
        List<AuditLoginLogEntity> candidates = loginLogMapper.selectList(
                new LambdaQueryWrapper<AuditLoginLogEntity>()
                        .eq(AuditLoginLogEntity::getArchived, false)
                        .lt(AuditLoginLogEntity::getCreatedAt, cutoff)
                        .orderByAsc(AuditLoginLogEntity::getCreatedAt)
        );
        return writeArchiveFile(new ArchiveJob("LOGIN_LOG", cutoff, candidates, triggeredBy, () -> {
            if (!candidates.isEmpty()) {
                List<UUID> ids = candidates.stream().map(AuditLoginLogEntity::getId).toList();
                loginLogMapper.update(new LambdaUpdateWrapper<AuditLoginLogEntity>()
                        .in(AuditLoginLogEntity::getId, ids)
                        .set(AuditLoginLogEntity::getArchived, true));
            }
        }));
    }

    /**
     * 将待归档记录序列化为 JSONL 文件写入本地归档目录，计算文件摘要并记录归档日志。
     */
    private AuditArchiveLogEntity writeArchiveFile(ArchiveJob job) {
        String auditType = job.auditType();
        List<?> records = job.records();
        AuditArchiveLogEntity logEntity = new AuditArchiveLogEntity();
        logEntity.setId(UuidV7Util.nextId());
        logEntity.setAuditType(auditType);
        logEntity.setCutoffTime(job.cutoff());
        logEntity.setRecordCount((long) records.size());
        logEntity.setTriggeredBy(job.triggeredBy());
        logEntity.setCreatedAt(OffsetDateTime.now());

        if (records.isEmpty()) {
            logEntity.setStatus("SKIPPED");
            logEntity.setArchivePath("-");
            logEntity.setFileSha256("-");
            archiveLogMapper.insert(logEntity);
            return logEntity;
        }

        try {
            Path dir = Path.of(archiveDir);
            Files.createDirectories(dir);
            String filename = auditType.toLowerCase(Locale.ROOT) + "-archive-" + FILE_TS.format(OffsetDateTime.now()) + ".jsonl";
            Path target = dir.resolve(filename);
            StringBuilder sb = new StringBuilder();
            for (Object rec : records) {
                sb.append(objectMapper.writeValueAsString(rec)).append('\n');
            }
            byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
            Files.write(target, bytes);
            String sha256 = AuditHashUtil.sha256Hex(sb.toString());
            job.markArchived().run();

            logEntity.setArchivePath(target.toString());
            logEntity.setFileSha256(sha256);
            logEntity.setStatus(AuditStatus.SUCCESS.name());
        } catch (Exception ex) {
            log.error("Archive {} failed: {}", auditType, ex.getMessage(), ex);
            logEntity.setStatus(AuditStatus.FAILED.name());
            logEntity.setArchivePath(ex.getMessage());
        }
        archiveLogMapper.insert(logEntity);
        return logEntity;
    }

    private String csvCell(Object val) {
        if (val == null) {
            return "";
        }
        String s = String.valueOf(val).replace("\"", "\"\"");
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s + "\"";
        }
        return s;
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            log.warn("Failed to serialize audit export object to JSON: {}", ex.getMessage(), ex);
            return null;
        }
    }

    private String toPrettyJson(Object value) {
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (Exception ex) {
            log.warn("Failed to serialize audit export object to pretty JSON: {}", ex.getMessage(), ex);
            return "{}";
        }
    }
}
