package com.cudx.cloud.job;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * CUDX 分布式定时任务调度中心启动类。
 */
@SpringBootApplication
@MapperScan("com.cudx.cloud.job.**.mapper")
public class CudxJobApplication {

    /**
     * 启动定时任务调度中心微服务。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(CudxJobApplication.class, args);
    }
}
