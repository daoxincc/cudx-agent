package com.cudx.cloud.system;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
@MapperScan("com.cudx.cloud.system.**.mapper")
public class CudxSystemServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(CudxSystemServiceApplication.class, args);
    }
}
