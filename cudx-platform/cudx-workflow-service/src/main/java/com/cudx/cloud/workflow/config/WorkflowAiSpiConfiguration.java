package com.cudx.cloud.workflow.config;

import com.cudx.cloud.api.workflow.ai.WorkflowAiExecutionClient;
import com.cudx.cloud.api.workflow.ai.WorkflowReleaseBundleClient;
import com.cudx.cloud.workflow.engine.spi.RemoteAgentRuntimeAiInvoker;
import com.cudx.cloud.workflow.engine.spi.WorkflowAiInvoker;
import com.cudx.cloud.workflow.mapper.WfDefinitionMapper;
import com.cudx.cloud.workflow.mapper.WfInstanceMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.service.registry.ImportHttpServices;

/**
 * 工作流 AI 能力 SPI 默认装配配置类。
 * <p>
 * 显式将 {@link WorkflowAiExecutionClient} 与 {@link WorkflowReleaseBundleClient} 注册至 {@code internal-services} 分组，
 * 复用 {@code cudx-common} 的负载均衡、用户上下文透传与内部 HMAC 签名拦截器；
 * 通过 {@code @Configuration} + {@link ConditionalOnMissingBean} 延迟装配默认远程实现，
 * 保证未来插件化 SPI 实现可无感覆盖。
 */
@Configuration
@ImportHttpServices(
        group = "internal-services",
        types = {WorkflowAiExecutionClient.class, WorkflowReleaseBundleClient.class}
)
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
