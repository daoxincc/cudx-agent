package com.cudx.cloud.audit.dto;

import com.cudx.cloud.audit.enums.AuditExportFormat;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.OffsetDateTime;

/**
 * 登录审计日志分页查询与合规导出参数 DTO。
 */
@Data
public class LoginLogQuery {

    /** 关键字（模糊匹配用户名或客户端 IP） */
    private String keyword;

    /** 事件类型（LOGIN / LOGOUT / SWITCH_ORG） */
    private String eventType;

    /** 认证方式（PASSWORD / OAUTH2） */
    private String loginMethod;

    /** 登录状态（SUCCESS / FAILED） */
    private String status;

    /** 链路追踪 TraceId */
    private String traceId;

    /** 开始时间（含） */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private OffsetDateTime startTime;

    /** 结束时间（含） */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private OffsetDateTime endTime;

    /** 页码（从 1 开始） */
    private int pageNum = 1;

    /** 每页条数 */
    private int pageSize = 20;

    /** 导出格式（xlsx / json，默认 xlsx） */
    private String format = AuditExportFormat.XLSX.code();
}
