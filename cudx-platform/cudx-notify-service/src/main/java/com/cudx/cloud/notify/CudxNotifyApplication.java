package com.cudx.cloud.notify;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * CUDX 消息通知中心启动类。
 */
@SpringBootApplication
@MapperScan("com.cudx.cloud.notify.**.mapper")
public class CudxNotifyApplication {

    /**
     * 启动消息通知中心微服务。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(CudxNotifyApplication.class, args);
    }
}
