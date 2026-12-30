package com.cudx.cloud.audit.dto;

import com.cudx.cloud.audit.enums.AuditExportFormat;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.OffsetDateTime;

/**
 * 数据变更审计查询与导出参数对象。
 */
@Data
public class DataChangeQuery {

    private String bizModule;
    private String bizTable;
    private String bizId;
    private String action;
    private String actorType;
    private String actorName;
    private String traceId;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private OffsetDateTime startTime;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private OffsetDateTime endTime;

    private int pageNum = 1;
    private int pageSize = 20;
    private String format = AuditExportFormat.XLSX.code();
}
