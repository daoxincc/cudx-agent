package com.cudx.cloud.audit.job;

import com.cudx.cloud.api.job.annotation.CudxJob;
import com.cudx.cloud.api.job.model.JobContext;
import com.cudx.cloud.api.job.model.JobResult;
import com.cudx.cloud.audit.entity.AuditArchiveLogEntity;
import com.cudx.cloud.audit.enums.AuditArchiveStatus;
import com.cudx.cloud.audit.service.AuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import java.util.List;
import java.util.Set;

/**
 * 审计数据冷热分离归档定时任务处理器（接入 {@code cudx-job-service} 统一分布式调度）。
 */
@Component
public class AuditArchiveJobHandler {

    private static final Logger log = LoggerFactory.getLogger(AuditArchiveJobHandler.class);

    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    /**
     * 构造审计冷热分离归档处理器。
     *
     * @param auditService 审计业务服务
     * @param objectMapper JSON 解析器
     */
    public AuditArchiveJobHandler(AuditService auditService, ObjectMapper objectMapper) {
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    /**
     * 执行审计热数据冷归档（支持 JSON 参数 {@code {"retentionDays": 90}}）。
     *
     * @param context 任务执行上下文
     * @return 执行结果摘要
     */
    @CudxJob(value = "auditColdHotArchiveJob", description = "每日将超过保留期的审计热数据归档至冷存储")
    public JobResult archiveColdHot(JobContext context) {
        Integer retentionDays = parseRetentionDays(context.getParam());
        context.log("开始执行审计数据冷热分离归档，保留天数参数={}", retentionDays != null ? retentionDays : "默认配置");
        // 只接受调度端传递的任务租户，避免使用任务参数或复用执行线程上的用户身份。
        if (!StringUtils.hasText(context.getTenantId())) {
            return JobResult.fail("未提供任务所属租户，已停止归档");
        }
        UserContext tenant = new UserContext(null, null, context.getTenantId().trim(), Set.of(), Set.of(), false);
        List<AuditArchiveLogEntity> logs = UserContextHolder.runWith(tenant,
                () -> auditService.runArchive(retentionDays, "cudx-job:" + context.getJobCode()));
        // 失败批次也记录候选行数，仅成功批次可计入已归档数量。
        long failed = logs.stream()
                .filter(item -> AuditArchiveStatus.FAILED.name().equals(item.getStatus()))
                .count();
        long totalArchived = logs.stream()
                .filter(item -> AuditArchiveStatus.SUCCESS.name().equals(item.getStatus()))
                .mapToLong(item -> item.getRecordCount() != null ? item.getRecordCount() : 0L)
                .sum();
        if (failed > 0) {
            context.log("审计冷热分离归档失败，失败 {} 个批次，已归档 {} 条记录", failed, totalArchived);
            return JobResult.fail("归档失败，共处理 " + logs.size() + " 个批次，失败 " + failed + " 个批次，归档记录 " + totalArchived + " 条");
        }
        context.log("审计冷热分离归档完成，生成 {} 条归档批次，累计归档 {} 条记录", logs.size(), totalArchived);
        return JobResult.success("归档完成，共处理 " + logs.size() + " 个批次，归档记录 " + totalArchived + " 条");
    }

    /**
     * 从调度任务 JSON 参数中解析热数据保留天数。
     *
     * @param param 任务参数 JSON 字符串
     * @return 正整数保留天数，未配置或解析失败时返回 {@code null}
     */
    private Integer parseRetentionDays(String param) {
        if (!StringUtils.hasText(param)) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(param);
            if (node != null && node.has("retentionDays") && node.get("retentionDays").asInt(0) > 0) {
                return node.get("retentionDays").asInt();
            }
        } catch (Exception ex) {
            log.warn("解析审计归档任务 JSON 参数失败，回退默认保留天数: param={}", param, ex);
        }
        return null;
    }
}
