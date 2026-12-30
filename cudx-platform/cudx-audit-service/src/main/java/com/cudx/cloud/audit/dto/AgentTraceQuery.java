package com.cudx.cloud.audit.dto;

import com.cudx.cloud.audit.enums.AuditExportFormat;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.OffsetDateTime;

/**
 * Agent 审计轨迹查询与导出参数对象。
 */
@Data
public class AgentTraceQuery {

    private String sessionId;
    private String traceId;
    private String stepType;
    private String riskLevel;
    private String modelName;
    private String actorName;
    private Boolean blocked;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private OffsetDateTime startTime;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private OffsetDateTime endTime;

    private int pageNum = 1;
    private int pageSize = 20;
    private String format = AuditExportFormat.XLSX.code();
}
