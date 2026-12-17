package com.cudx.cloud.workflow.dto;

/**
 * 人工审批任务退回至指定历史节点请求。
 *
 * @param targetNodeId 目标历史节点 ID
 * @param comment      退回原因
 */
public record ReturnTaskRequest(
        String targetNodeId,
        String comment
) {}
