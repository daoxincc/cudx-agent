package com.cudx.cloud.workflow.engine.spi;

import com.cudx.cloud.api.workflow.ai.WorkflowAiExecutionClient;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 工作流 AI 能力 SPI 默认装配配置类。
 * <p>
 * 通过 {@code @Configuration} + {@link ConditionalOnMissingBean} 延迟在组件扫描完成后装配默认远程实现，
 * 避免直接在 {@code @Component} 上标注条件注解导致条件误判，同时保证未来插件化 SPI 实现可无感覆盖。
 */
@Configuration
public class WorkflowAiSpiConfiguration {

    /**
     * 当容器中不存在自定义 {@link WorkflowAiInvoker} 插件实现时，装配默认远程执行适配器。
     *
     * @param aiExecutionClient 工作流 AI 执行内部客户端契约
     * @param instanceMapper    流程实例 Mapper
     * @param definitionMapper  流程定义 Mapper
     * @return 默认远程 AI 执行 SPI 实现
     */
    @Bean
    @ConditionalOnMissingBean(WorkflowAiInvoker.class)
    public WorkflowAiInvoker workflowAiInvoker(
            WorkflowAiExecutionClient aiExecutionClient,
            WfInstanceMapper instanceMapper,
            WfDefinitionMapper definitionMapper
    ) {
        return new RemoteAgentRuntimeAiInvoker(aiExecutionClient, instanceMapper, definitionMapper);
    }
}
