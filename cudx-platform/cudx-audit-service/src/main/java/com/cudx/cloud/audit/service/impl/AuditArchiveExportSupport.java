package com.cudx.cloud.audit.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.audit.entity.AuditAgentTraceEntity;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import com.cudx.cloud.audit.entity.AuditDataChangeEntity;
import com.cudx.cloud.audit.entity.AuditLoginLogEntity;
import com.cudx.cloud.audit.enums.AuditArchiveStatus;
import com.cudx.cloud.audit.enums.AuditCategory;
import com.cudx.cloud.audit.enums.AuditErrorCode;
import com.cudx.cloud.audit.enums.AuditExportFormat;
import com.cudx.cloud.audit.mapper.AuditAgentTraceMapper;
import com.cudx.cloud.audit.mapper.AuditArchiveLogMapper;
import com.cudx.cloud.audit.mapper.AuditDataChangeMapper;
import com.cudx.cloud.audit.mapper.AuditLoginLogMapper;
import com.cudx.cloud.audit.service.AuditPolicyService;
import com.cudx.cloud.audit.service.AuditService;
import com.cudx.cloud.common.audit.AuditHashUtil;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.export.core.ExcelExporter;
import com.cudx.cloud.export.model.ExportColumnDef;
import com.cudx.cloud.export.model.ExportFile;
import com.cudx.cloud.export.model.ExportSheetSpec;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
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
    private ExcelExporter excelExporter;
    private AuditPolicyService policyService;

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
     * 注入流式 Excel 导出器（由 {@code cudx-export-spring-boot-starter} 自动装配）。
     *
     * @param excelExporter Excel 导出器
     */
    @Autowired
    public void setExcelExporter(ExcelExporter excelExporter) {
        this.excelExporter = excelExporter;
    }

    /**
     * 可选注入动态审计策略服务，实时读取热数据保留天数。
     *
     * @param policyService 审计策略服务
     */
    @Autowired(required = false)
    public void setPolicyService(AuditPolicyService policyService) {
        this.policyService = policyService;
    }

    /**
     * 审计冷热分离归档作业上下文。
     */
    private record ArchiveJob(
            AuditCategory category,
            OffsetDateTime cutoff,
            List<?> records,
            String triggeredBy,
            Runnable markArchived
    ) {}

    /**
     * 带水印合规导出上下文。
     *
     * @param prefix   文件名前缀
     * @param format   导出格式（xlsx / json）
     * @param exporter 导出人
     * @param rows     待导出记录列表
     * @param category 审计导出分类
     */
    public record ExportContext(
            String prefix,
            String format,
            String exporter,
            List<?> rows,
            AuditCategory category
    ) {}

    /**
     * 返回当前配置的热数据保留天数。
     *
     * @return 热数据保留天数
     */
    public int getHotRetentionDays() {
        if (policyService != null) {
            return policyService.getEffectivePolicy(UserContextHolder.tenantIdOrDefault()).hotRetentionDays();
        }
        return hotRetentionDays;
    }

    /**
     * 查询所有冷热分离归档历史记录。
     *
     * @return 按创建时间倒序排列的归档日志列表
     */
    public List<AuditArchiveLogEntity> listArchiveLogs() {
        return archiveLogMapper.selectList(
                new LambdaQueryWrapper<AuditArchiveLogEntity>()
                        .eq(AuditArchiveLogEntity::getTenantId, UserContextHolder.tenantIdOrDefault())
                        .orderByDesc(AuditArchiveLogEntity::getCreatedAt)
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
        String tenantId = UserContextHolder.tenantIdOrDefault();
        archiveLogMapper.lockTenant(tenantId);
        int days = (retentionDays != null && retentionDays > 0) ? retentionDays : getHotRetentionDays();
        OffsetDateTime cutoff = OffsetDateTime.now().minusDays(days);
        String operator = (triggeredBy != null && !triggeredBy.isBlank()) ? triggeredBy.trim() : "system";
        List<AuditArchiveLogEntity> logs = new ArrayList<>();
        logs.add(archiveDataChangesBefore(tenantId, cutoff, operator));
        logs.add(archiveAgentTracesBefore(tenantId, cutoff, operator));
        logs.add(archiveLoginLogsBefore(tenantId, cutoff, operator));
        return logs;
    }

    /**
     * 受控下载指定批次的冷归档 JSONL 文件，强制校验租户归属、归档状态与目录安全边界。
     *
     * @param archiveId 归档批次记录 ID
     * @return 归档文件载荷
     */
    public AuditService.ExportPayload downloadArchive(UUID archiveId) {
        String tenantId = UserContextHolder.tenantIdOrDefault();
        AuditArchiveLogEntity record = archiveLogMapper.selectOne(
                new LambdaQueryWrapper<AuditArchiveLogEntity>()
                        .eq(AuditArchiveLogEntity::getId, archiveId)
                        .eq(AuditArchiveLogEntity::getTenantId, tenantId)
        );
        if (record == null) {
            // 归档记录不存在
            throw BusinessException.of(AuditErrorCode.ARCHIVE_NOT_FOUND);
        }
        String rawPath = record.getArchivePath();
        if (!AuditArchiveStatus.SUCCESS.name().equals(record.getStatus())
                || rawPath == null || rawPath.isBlank() || "-".equals(rawPath.trim())) {
            // 归档文件不可用或尚未生成
            throw BusinessException.of(AuditErrorCode.ARCHIVE_FILE_UNAVAILABLE);
        }
        Path baseDir = Path.of(archiveDir).toAbsolutePath().normalize();
        Path filePath = Path.of(rawPath).toAbsolutePath().normalize();
        // 防路径穿越：归档文件必须严格位于受控归档目录内
        if (!filePath.startsWith(baseDir) || !Files.isRegularFile(filePath)) {
            // 归档文件不可用或尚未生成
            throw BusinessException.of(AuditErrorCode.ARCHIVE_FILE_UNAVAILABLE);
        }
        try {
            byte[] content = Files.readAllBytes(filePath);
            String filename = filePath.getFileName() != null
                    ? filePath.getFileName().toString()
                    : "audit-archive-" + archiveId + ".jsonl";
            return new AuditService.ExportPayload(filename, "application/x-ndjson;charset=UTF-8", content);
        } catch (IOException ex) {
            log.warn("读取审计冷归档文件失败: archiveId={}, reason={}", archiveId, ex.getMessage(), ex);
            // 归档文件不可用或尚未生成
            throw BusinessException.of(AuditErrorCode.ARCHIVE_FILE_UNAVAILABLE);
        }
    }

    /**
     * 根据导出格式构造带合规水印的导出文件（支持 JSON 与 XLSX 电子表格）。
     *
     * @param ctx 导出上下文
     * @return 导出文件载荷
     */
    public AuditService.ExportPayload buildWatermarkedExport(ExportContext ctx) {
        String prefix = ctx.prefix();
        String format = ctx.format();
        String exporter = ctx.exporter();
        List<?> rows = ctx.rows();
        AuditCategory category = ctx.category();
        String safeExporter = (exporter != null && !exporter.isBlank()) ? exporter.trim() : "unknown";
        OffsetDateTime exportedAt = OffsetDateTime.now();
        String ts = FILE_TS.format(exportedAt);
        boolean isJson = AuditExportFormat.isJson(format);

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

        if (excelExporter == null) {
            throw new IllegalStateException("ExcelExporter Bean 未装配，请检查 cudx-export-spring-boot-starter 配置");
        }
        String watermarkBanner = "CUDX 审计合规导出 | 导出人=" + safeExporter
                + " | 导出时间=" + exportedAt
                + " | 记录数=" + rows.size()
                + " | 仅限内部合规审计使用";
        ExportSheetSpec<?> sheetSpec = buildAuditSheetSpec(category, watermarkBanner, rows);
        ExportFile exported = excelExporter.exportFile(prefix, sheetSpec);
        return new AuditService.ExportPayload(exported.filename(), exported.contentType(), exported.content());
    }

    /**
     * 按审计分类构建带合规水印横幅的 Excel 导出工作表规格。
     *
     * @param category 审计分类
     * @param banner   合规水印横幅文案
     * @param rows     待导出视图记录列表
     * @return Excel 工作表导出规格
     */
    @SuppressWarnings("unchecked")
    private ExportSheetSpec<?> buildAuditSheetSpec(AuditCategory category, String banner, List<?> rows) {
        if (category == AuditCategory.DATA_CHANGE) {
            List<AuditService.DataChangeView> typedRows = (List<AuditService.DataChangeView>) rows;
            return ExportSheetSpec.withBanner("数据变更审计", banner, List.of(
                    ExportColumnDef.of("序号", 12, AuditService.DataChangeView::seqNo),
                    ExportColumnDef.of("时间", 22, AuditService.DataChangeView::createdAt),
                    ExportColumnDef.of("业务模块", 18, AuditService.DataChangeView::bizModule),
                    ExportColumnDef.of("业务表", 24, AuditService.DataChangeView::bizTable),
                    ExportColumnDef.of("业务主键", 38, AuditService.DataChangeView::bizId),
                    ExportColumnDef.of("操作类型", 12, AuditService.DataChangeView::action),
                    ExportColumnDef.of("主体类型", 12, AuditService.DataChangeView::actorType),
                    ExportColumnDef.of("操作人", 16, AuditService.DataChangeView::actorName),
                    ExportColumnDef.of("TraceId", 34, AuditService.DataChangeView::traceId),
                    ExportColumnDef.of("客户端 IP", 20, AuditService.DataChangeView::clientIp),
                    ExportColumnDef.of("变更原因", 28, AuditService.DataChangeView::reason),
                    ExportColumnDef.of("记录哈希", 36, AuditService.DataChangeView::recordHash)
            ), typedRows);
        }
        if (category == AuditCategory.AGENT_TRACE) {
            List<AuditService.AgentTraceView> typedRows = (List<AuditService.AgentTraceView>) rows;
            return ExportSheetSpec.withBanner("Agent 审计轨迹", banner, List.of(
                    ExportColumnDef.of("序号", 12, AuditService.AgentTraceView::seqNo),
                    ExportColumnDef.of("时间", 22, AuditService.AgentTraceView::createdAt),
                    ExportColumnDef.of("会话 ID", 36, AuditService.AgentTraceView::sessionId),
                    ExportColumnDef.of("轮次 ID", 24, AuditService.AgentTraceView::turnId),
                    ExportColumnDef.of("步骤类型", 16, AuditService.AgentTraceView::stepType),
                    ExportColumnDef.of("操作人", 16, AuditService.AgentTraceView::actorName),
                    ExportColumnDef.of("模型名称", 22, AuditService.AgentTraceView::modelName),
                    ExportColumnDef.of("工具名称", 22, AuditService.AgentTraceView::toolName),
                    ExportColumnDef.of("风险等级", 12, AuditService.AgentTraceView::riskLevel),
                    ExportColumnDef.of("总 Token", 14, AuditService.AgentTraceView::totalTokens),
                    ExportColumnDef.of("预估费用", 14, AuditService.AgentTraceView::estimatedCost),
                    ExportColumnDef.of("耗时(ms)", 14, AuditService.AgentTraceView::latencyMs),
                    ExportColumnDef.of("状态", 12, AuditService.AgentTraceView::status),
                    ExportColumnDef.of("是否拦截", 12, AuditService.AgentTraceView::blocked),
                    ExportColumnDef.of("TraceId", 34, AuditService.AgentTraceView::traceId),
                    ExportColumnDef.of("记录哈希", 36, AuditService.AgentTraceView::recordHash)
            ), typedRows);
        }
        List<AuditService.LoginLogView> typedRows = (List<AuditService.LoginLogView>) rows;
        return ExportSheetSpec.withBanner("登录审计日志", banner, List.of(
                ExportColumnDef.of("时间", 22, AuditService.LoginLogView::createdAt),
                ExportColumnDef.of("用户名", 16, AuditService.LoginLogView::username),
                ExportColumnDef.of("用户 ID", 38, AuditService.LoginLogView::userId),
                ExportColumnDef.of("事件类型", 14, AuditService.LoginLogView::eventType),
                ExportColumnDef.of("认证方式", 14, AuditService.LoginLogView::loginMethod),
                ExportColumnDef.of("结果状态", 12, AuditService.LoginLogView::status),
                ExportColumnDef.of("登录 IP", 24, AuditService.LoginLogView::clientIp),
                ExportColumnDef.of("操作系统", 16, AuditService.LoginLogView::os),
                ExportColumnDef.of("浏览器", 16, AuditService.LoginLogView::browser),
                ExportColumnDef.of("客户端 ID", 18, AuditService.LoginLogView::clientId),
                ExportColumnDef.of("失败原因", 28, AuditService.LoginLogView::failureReason),
                ExportColumnDef.of("TraceId", 34, AuditService.LoginLogView::traceId)
        ), typedRows);
    }

    /**
     * 归档指定截止时间之前的未归档数据变更审计记录。
     *
     * @param tenantId    租户编号
     * @param cutoff      冷热数据分界截止时间
     * @param triggeredBy 触发人或调度任务标识
     * @return 本次生成的归档日志实体
     */
    private AuditArchiveLogEntity archiveDataChangesBefore(String tenantId, OffsetDateTime cutoff, String triggeredBy) {
        List<AuditDataChangeEntity> candidates = dataChangeMapper.selectList(
                new LambdaQueryWrapper<AuditDataChangeEntity>()
                        .eq(AuditDataChangeEntity::getTenantId, tenantId)
                        .eq(AuditDataChangeEntity::getArchived, false)
                        .lt(AuditDataChangeEntity::getCreatedAt, cutoff)
                        .orderByAsc(AuditDataChangeEntity::getSeqNo)
        );
        return writeArchiveFile(new ArchiveJob(AuditCategory.DATA_CHANGE, cutoff, candidates, triggeredBy, () -> {
            if (!candidates.isEmpty()) {
                List<UUID> ids = candidates.stream().map(AuditDataChangeEntity::getId).toList();
                dataChangeMapper.update(new LambdaUpdateWrapper<AuditDataChangeEntity>()
                        .eq(AuditDataChangeEntity::getTenantId, tenantId)
                        .in(AuditDataChangeEntity::getId, ids)
                        .set(AuditDataChangeEntity::getArchived, true));
            }
        }));
    }

    /**
     * 归档指定截止时间之前的未归档 Agent 审计轨迹记录。
     *
     * @param tenantId    租户编号
     * @param cutoff      冷热数据分界截止时间
     * @param triggeredBy 触发人或调度任务标识
     * @return 本次生成的归档日志实体
     */
    private AuditArchiveLogEntity archiveAgentTracesBefore(String tenantId, OffsetDateTime cutoff, String triggeredBy) {
        List<AuditAgentTraceEntity> candidates = agentTraceMapper.selectList(
                new LambdaQueryWrapper<AuditAgentTraceEntity>()
                        .eq(AuditAgentTraceEntity::getTenantId, tenantId)
                        .eq(AuditAgentTraceEntity::getArchived, false)
                        .lt(AuditAgentTraceEntity::getCreatedAt, cutoff)
                        .orderByAsc(AuditAgentTraceEntity::getSeqNo)
        );
        return writeArchiveFile(new ArchiveJob(AuditCategory.AGENT_TRACE, cutoff, candidates, triggeredBy, () -> {
            if (!candidates.isEmpty()) {
                List<UUID> ids = candidates.stream().map(AuditAgentTraceEntity::getId).toList();
                agentTraceMapper.update(new LambdaUpdateWrapper<AuditAgentTraceEntity>()
                        .eq(AuditAgentTraceEntity::getTenantId, tenantId)
                        .in(AuditAgentTraceEntity::getId, ids)
                        .set(AuditAgentTraceEntity::getArchived, true));
            }
        }));
    }

    /**
     * 归档指定截止时间之前的未归档登录审计日志记录。
     *
     * @param tenantId    租户编号
     * @param cutoff      冷热数据分界截止时间
     * @param triggeredBy 触发人或调度任务标识
     * @return 本次生成的归档日志实体
     */
    private AuditArchiveLogEntity archiveLoginLogsBefore(String tenantId, OffsetDateTime cutoff, String triggeredBy) {
        List<AuditLoginLogEntity> candidates = loginLogMapper.selectList(
                new LambdaQueryWrapper<AuditLoginLogEntity>()
                        .eq(AuditLoginLogEntity::getTenantId, tenantId)
                        .eq(AuditLoginLogEntity::getArchived, false)
                        .lt(AuditLoginLogEntity::getCreatedAt, cutoff)
                        .orderByAsc(AuditLoginLogEntity::getCreatedAt)
        );
        return writeArchiveFile(new ArchiveJob(AuditCategory.LOGIN_LOG, cutoff, candidates, triggeredBy, () -> {
            if (!candidates.isEmpty()) {
                List<UUID> ids = candidates.stream().map(AuditLoginLogEntity::getId).toList();
                loginLogMapper.update(new LambdaUpdateWrapper<AuditLoginLogEntity>()
                        .eq(AuditLoginLogEntity::getTenantId, tenantId)
                        .in(AuditLoginLogEntity::getId, ids)
                        .set(AuditLoginLogEntity::getArchived, true));
            }
        }));
    }

    /**
     * 将待归档记录序列化为 JSONL 文件写入本地归档目录，计算文件摘要并记录归档日志。
     *
     * @param job 审计冷热分离归档作业上下文
     * @return 持久化后的归档日志实体
     */
    private AuditArchiveLogEntity writeArchiveFile(ArchiveJob job) {
        String auditType = job.category().name();
        List<?> records = job.records();
        AuditArchiveLogEntity logEntity = new AuditArchiveLogEntity();
        logEntity.setId(UuidV7Util.nextId());
        logEntity.setTenantId(UserContextHolder.tenantIdOrDefault());
        logEntity.setAuditType(auditType);
        logEntity.setCutoffTime(job.cutoff());
        logEntity.setRecordCount((long) records.size());
        logEntity.setTriggeredBy(job.triggeredBy());

        if (records.isEmpty()) {
            logEntity.setStatus(AuditArchiveStatus.SKIPPED.name());
            logEntity.setArchivePath("-");
            logEntity.setFileSha256("-");
            archiveLogMapper.insert(logEntity);
            return logEntity;
        }

        Path created = null;
        try {
            // 先将冷数据按行序列化为 JSONL 文件并落盘，再计算文件 SHA-256 校验摘要，最后标记热表记录已归档
            Path dir = Path.of(archiveDir);
            Files.createDirectories(dir);
            String filename = auditType.toLowerCase(Locale.ROOT) + "-archive-" + logEntity.getId() + ".jsonl";
            Path target = dir.resolve(filename);
            StringBuilder sb = new StringBuilder();
            for (Object rec : records) {
                sb.append(objectMapper.writeValueAsString(rec)).append('\n');
            }
            byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
            // 独占创建成功后才取得清理权，避免误删同名历史文件。
            try (var output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
                created = target;
                output.write(bytes);
            }
            String sha256 = AuditHashUtil.sha256Hex(sb.toString());
            job.markArchived().run();
            cleanOnRollback(target);

            logEntity.setArchivePath(target.toString());
            logEntity.setFileSha256(sha256);
            logEntity.setStatus(AuditArchiveStatus.SUCCESS.name());
        } catch (Exception ex) {
            if (created != null) {
                deleteArchive(created);
            }
            log.error("审计数据冷热归档失败: auditType={}, reason={}", auditType, ex.getMessage(), ex);
            logEntity.setStatus(AuditArchiveStatus.FAILED.name());
            logEntity.setArchivePath("-");
        }
        archiveLogMapper.insert(logEntity);
        return logEntity;
    }

    /**
     * 将对象序列化为紧凑 JSON 字符串，序列化失败时记录告警并返回 {@code null}。
     *
     * @param value 待序列化对象
     * @return JSON 字符串或 {@code null}
     */
    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            log.warn("审计导出对象序列化为 JSON 失败: {}", ex.getMessage(), ex);
            return null;
        }
    }

    /**
     * 将对象序列化为格式化 JSON 字符串，序列化失败时记录告警并返回空对象文本。
     *
     * @param value 待序列化对象
     * @return 格式化后的 JSON 字符串
     */
    private String toPrettyJson(Object value) {
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (Exception ex) {
            log.warn("审计导出对象序列化为格式化 JSON 失败: {}", ex.getMessage(), ex);
            return "{}";
        }
    }

    /**
     * 仅在事务明确回滚时清理本批文件，提交结果未知时保留文件供核对。
     *
     * @param target 本次创建的归档文件
     */
    private void cleanOnRollback(Path target) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                /**
                 * 按事务最终状态处理归档文件。
                 *
                 * @param status 事务完成状态
                 */
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_ROLLED_BACK) {
                        deleteArchive(target);
                    }
                }
            });
        }
    }

    /**
     * 删除未提交文件，记录清理异常并保留原失败原因。
     *
     * @param target 本次创建的归档文件
     */
    private void deleteArchive(Path target) {
        try {
            Files.deleteIfExists(target);
        } catch (IOException | SecurityException ex) {
            log.warn("清理未提交的审计归档文件失败，文件名={}", target.getFileName(), ex);
        }
    }
}
