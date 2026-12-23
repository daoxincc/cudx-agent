package com.cudx.cloud.runtime.config;

import com.cudx.cloud.runtime.execution.AgentRunCoordinator;
import com.cudx.cloud.runtime.tool.ToolExecutionGuard;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.charset.StandardCharsets;

/**
 * Agent 运行时 Redis Pub/Sub 跨实例取消信号订阅配置。
 */
@Configuration
public class AgentRuntimeRedisConfig {

    /**
     * 订阅集群取消广播通道，使任意副本收到的取消请求都能精准中止目标节点上的运行任务。
     *
     * @param connectionFactory Redis 连接工厂
     * @param coordinator       Agent 运行态协同器
     * @return Redis 消息监听容器
     */
    @Bean
    @ConditionalOnBean(RedisConnectionFactory.class)
    public RedisMessageListenerContainer agentRunCancelListenerContainer(
            RedisConnectionFactory connectionFactory,
            AgentRunCoordinator coordinator,
            ToolExecutionGuard toolExecutionGuard
    ) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        MessageListener cancelListener = (message, pattern) -> {
            String runId = new String(message.getBody(), StandardCharsets.UTF_8).trim();
            coordinator.handleRemoteCancelSignal(runId);
        };
        MessageListener approvalListener = (message, pattern) -> {
            String payload = new String(message.getBody(), StandardCharsets.UTF_8).trim();
            toolExecutionGuard.handleRemoteApprovalSignal(payload);
        };
        container.addMessageListener(cancelListener, new ChannelTopic(AgentRunCoordinator.REDIS_CANCEL_CHANNEL));
        container.addMessageListener(approvalListener, new ChannelTopic(ToolExecutionGuard.REDIS_APPROVAL_CHANNEL));
        return container;
    }
}
