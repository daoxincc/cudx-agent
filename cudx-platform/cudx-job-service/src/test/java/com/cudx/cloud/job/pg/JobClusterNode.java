package com.cudx.cloud.job.pg;

import com.cudx.cloud.api.job.config.CudxJobExecutorProperties;
import com.cudx.cloud.api.notify.NoticeSender;
import com.cudx.cloud.job.mapper.JobInfoMapper;
import com.cudx.cloud.job.mapper.JobLogMapper;
import com.cudx.cloud.job.scheduler.CudxJobSchedulerProperties;
import com.cudx.cloud.job.scheduler.JobAlarmService;
import com.cudx.cloud.job.scheduler.JobDispatcher;
import com.cudx.cloud.job.scheduler.JobSchedulerEngine;
import com.cudx.cloud.job.scheduler.ScheduleTimeCalculator;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.cloud.client.discovery.simple.SimpleDiscoveryClient;
import org.springframework.cloud.client.discovery.simple.SimpleDiscoveryProperties;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/** 独立进程中的调度节点，通过标准输入同步启动，父进程退出时自动停止。 */
public final class JobClusterNode {

    private JobClusterNode() {
    }

    /**
     * 在独立连接池上运行真实调度、计划恢复和 HTTP 派发。
     *
     * @param args 就绪标记路径和派发次数文件路径
     * @throws IOException 控制通道或文件读写失败
     */
    public static void main(String[] args) throws IOException {
        try (var context = new SpringApplicationBuilder(JobPgTestApplication.class)
                .web(WebApplicationType.NONE)
                .run("--spring.cloud.nacos.config.enabled=false", "--spring.cloud.nacos.discovery.enabled=false")) {
            var alarm = new JobAlarmService(context.getBeanProvider(NoticeSender.class));
            var logs = context.getBean(JobLogMapper.class);
            var count = new AtomicInteger();
            var dispatcher = new JobDispatcher(new SimpleDiscoveryClient(new SimpleDiscoveryProperties()),
                    logs, new CudxJobExecutorProperties(), alarm) {
                /** {@inheritDoc} */
                @Override
                public UUID dispatch(DispatchCommand command) {
                    UUID id = super.dispatch(command);
                    count.incrementAndGet();
                    return id;
                }
            };
            var properties = new CudxJobSchedulerProperties();
            properties.setPreReadSeconds(15);
            properties.setBatchSize(20);
            var node = new JobSchedulerEngine(properties, context.getBean(JobInfoMapper.class), logs,
                    new ScheduleTimeCalculator(), dispatcher, alarm,
                    new TransactionTemplate(context.getBean(PlatformTransactionManager.class)));
            try {
                Files.createFile(Path.of(args[0]));
                if (System.in.read() != -1) {
                    node.start();
                    node.wakeUp();
                    System.in.read();
                }
            } finally {
                node.stop();
                context.getAutowireCapableBeanFactory().destroyBean(dispatcher);
                Files.writeString(Path.of(args[1]), count.toString());
            }
        }
    }
}
