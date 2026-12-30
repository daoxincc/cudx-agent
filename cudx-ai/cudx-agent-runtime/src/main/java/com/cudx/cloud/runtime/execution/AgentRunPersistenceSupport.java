package com.cudx.cloud.runtime.execution;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.runtime.entity.AgentRunEntity;
import com.cudx.cloud.runtime.entity.ChatMessageEntity;
import com.cudx.cloud.runtime.enums.AgentRunStatus;
import com.cudx.cloud.runtime.enums.ChatMessageStatus;
import com.cudx.cloud.runtime.mapper.AgentRunMapper;
import com.cudx.cloud.runtime.mapper.ChatMessageMapper;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.function.Consumer;

/**
 * Agent 运行任务持久化与僵尸任务回收协作者。
 * <p>
 * 封装 {@code agent_run} 与 {@code chat_message} 相关的运行记录写入、心跳局部更新、
 * 终态收敛以及超时僵尸任务扫描恢复逻辑。
 */
@Slf4j
final class AgentRunPersistenceSupport {

    private final AgentRunMapper agentRunMapper;
    private final ChatMessageMapper chatMessageMapper;

    /**
     * 构造运行任务持久化协作者。
     *
     * @param agentRunMapper    运行任务 Mapper（可为 {@code null}）
     * @param chatMessageMapper 消息 Mapper（可为 {@code null}）
     */
    AgentRunPersistenceSupport(AgentRunMapper agentRunMapper, ChatMessageMapper chatMessageMapper) {
        this.agentRunMapper = agentRunMapper;
        this.chatMessageMapper = chatMessageMapper;
    }

    /**
     * 判断运行任务持久化能力是否可用。
     *
     * @return 已注入 {@link AgentRunMapper} 返回 {@code true}
     */
    boolean isAvailable() {
        return agentRunMapper != null;
    }

    /**
     * 按运行 ID 查询持久化运行记录。
     *
     * @param runId 运行 ID
     * @return 运行记录实体，未注入 Mapper 或记录不存在时返回 {@code null}
     */
    AgentRunEntity findByRunId(String runId) {
        if (agentRunMapper == null) {
            return null;
        }
        return agentRunMapper.selectById(runId);
    }

    /**
     * 持久化新启动的运行任务记录（状态初始化为 {@code RUNNING}）。
     *
     * @param cmd    运行任务启动参数
     * @param nodeId 当前执行节点标识
     */
    void insertRunningRecord(AgentRunCoordinator.StartRunCommand cmd, String nodeId) {
        if (agentRunMapper == null) {
            return;
        }
        try {
            OffsetDateTime now = OffsetDateTime.now();
            AgentRunEntity entity = new AgentRunEntity();
            entity.setRunId(cmd.runId());
            entity.setTenantId(cmd.tenantId());
            entity.setUserId(cmd.userId());
            entity.setSessionId(cmd.sessionId());
            entity.setUserMsgId(cmd.userMsgId());
            entity.setAssistantMsgId(cmd.assistantMsgId());
            entity.setNodeId(nodeId);
            entity.setStatus(AgentRunStatus.RUNNING.name());
            entity.setHeartbeatAt(now);
            entity.setStartedAt(now);
            agentRunMapper.insert(entity);
        } catch (Exception ex) {
            log.warn("持久化 agent_run 运行记录失败: runId={}, reason={}", cmd.runId(), ex.getMessage());
        }
    }

    /**
     * 将运行任务局部更新为指定终态并记录结束时间与截断后的错误说明。
     *
     * @param runId        运行 ID
     * @param finalStatus  终态枚举
     * @param errorMessage 错误说明（可为 {@code null}）
     */
    void markTerminalStatus(String runId, AgentRunStatus finalStatus, String errorMessage) {
        if (agentRunMapper == null) {
            return;
        }
        try {
            agentRunMapper.update(new LambdaUpdateWrapper<AgentRunEntity>()
                    .eq(AgentRunEntity::getRunId, runId)
                    .set(AgentRunEntity::getStatus, finalStatus.name())
                    .set(AgentRunEntity::getErrorMessage, AgentRunEventBufferSupport.truncate(errorMessage, 1000))
                    .set(AgentRunEntity::getFinishedAt, OffsetDateTime.now()));
        } catch (Exception ex) {
            log.warn("更新 agent_run 终态失败: runId={}, status={}, reason={}",
                    runId, finalStatus, ex.getMessage());
        }
    }

    /**
     * 局部刷新指定运行任务的心跳时间（仅限 {@code RUNNING} 状态，避免覆盖终态）。
     *
     * @param runId 运行 ID
     * @param now   当前心跳时间
     */
    void refreshHeartbeat(String runId, OffsetDateTime now) {
        if (agentRunMapper == null) {
            return;
        }
        try {
            agentRunMapper.update(new LambdaUpdateWrapper<AgentRunEntity>()
                    .eq(AgentRunEntity::getRunId, runId)
                    .eq(AgentRunEntity::getStatus, AgentRunStatus.RUNNING.name())
                    .set(AgentRunEntity::getHeartbeatAt, now));
        } catch (Exception ex) {
            log.debug("刷新 agent_run 心跳时间失败: runId={}, reason={}", runId, ex.getMessage());
        }
    }

    /**
     * 扫描并回收超过心跳超时阈值的僵尸 {@code RUNNING} 任务，将运行记录与流式助手消息原子收敛为 {@code ERROR} 终态。
     *
     * @param staleThreshold 心跳超时阈值
     * @param onRecovered    单条任务成功回收后的回调（用于释放会话锁）
     * @return 本次回收的僵尸任务数量
     */
    int recoverStaleRuns(Duration staleThreshold, Consumer<AgentRunEntity> onRecovered) {
        if (agentRunMapper == null) {
            return 0;
        }
        OffsetDateTime cutoff = OffsetDateTime.now().minus(staleThreshold);
        List<AgentRunEntity> staleRuns = agentRunMapper.selectList(new LambdaQueryWrapper<AgentRunEntity>()
                .eq(AgentRunEntity::getStatus, AgentRunStatus.RUNNING.name())
                .lt(AgentRunEntity::getHeartbeatAt, cutoff));
        int recovered = 0;
        for (AgentRunEntity run : staleRuns) {
            int updated = agentRunMapper.update(new LambdaUpdateWrapper<AgentRunEntity>()
                    .eq(AgentRunEntity::getRunId, run.getRunId())
                    .eq(AgentRunEntity::getStatus, AgentRunStatus.RUNNING.name())
                    .set(AgentRunEntity::getStatus, AgentRunStatus.ERROR.name())
                    .set(AgentRunEntity::getErrorMessage, "服务重启或执行超时，任务已安全终止")
                    .set(AgentRunEntity::getFinishedAt, OffsetDateTime.now()));
            if (updated > 0) {
                recovered++;
                if (onRecovered != null) {
                    onRecovered.accept(run);
                }
                if (chatMessageMapper != null && run.getAssistantMsgId() != null) {
                    chatMessageMapper.update(new LambdaUpdateWrapper<ChatMessageEntity>()
                            .eq(ChatMessageEntity::getId, run.getAssistantMsgId())
                            .eq(ChatMessageEntity::getStatus, ChatMessageStatus.STREAMING.name())
                            .set(ChatMessageEntity::getStatus, ChatMessageStatus.ERROR.name()));
                }
            }
        }
        if (recovered > 0) {
            log.warn("已恢复 {} 个超过 {} 秒无心跳的僵尸 RUNNING 运行任务", recovered, staleThreshold.toSeconds());
        }
        return recovered;
    }
}
