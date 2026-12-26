package com.cudx.cloud.runtime.dto;

import com.cudx.cloud.runtime.constant.TraceConstants;
import lombok.Data;

/**
 * Agent Trace Run 分页多条件筛选参数对象。
 */
@Data
public class AgentTraceRunQuery {

    /** 当前页码（从 1 开始） */
    private int pageNum = 1;

    /** 每页记录数 */
    private int pageSize = TraceConstants.DEFAULT_PAGE_SIZE;

    /** 起始时间（ISO-8601 字符串，含） */
    private String startTime;

    /** 截止时间（ISO-8601 字符串，含） */
    private String endTime;

    /** Agent 应用编码（模糊或精确） */
    private String agentCode;

    /** Agent 版本号 */
    private String agentVersion;

    /** 触发用户 ID 或用户名关键词 */
    private String userKeyword;

    /** 模型名称 */
    private String modelName;

    /** 运行状态（RUNNING / SUCCESS / ERROR / CANCELLED） */
    private String status;

    /** 来源场景（CHAT / WORKFLOW / SYSTEM） */
    private String sourceScene;

    /** 最小总耗时阈值（毫秒） */
    private Long minDurationMs;

    /** 仅看包含错误的链路 */
    private Boolean hasError;

    /** 仅看触发过 HITL 审批的链路 */
    private Boolean hasHitl;

    /** 关键词（匹配 runId / traceId / 输入或输出摘要） */
    private String keyword;
}
