package com.cudx.cloud.job.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 新增或编辑定时任务请求体。
 */
@Data
public class JobInfoSaveRequest {

    @NotBlank(message = "任务编码不能为空")
    private String jobCode;

    @NotBlank(message = "任务名称不能为空")
    private String jobName;

    private String jobGroup = "platform";
    private String executorType = "BEAN";
    private String serviceName;

    @NotBlank(message = "处理器名称或目标 URL 不能为空")
    private String handlerName;

    private String jobParam = "";
    private String scheduleType = "CRON";

    @NotBlank(message = "调度配置不能为空")
    private String scheduleConf;

    private String routeStrategy = "ROUND_ROBIN";
    private String blockStrategy = "DISCARD_LATER";
    private String misfireStrategy = "IGNORE";
    private Integer timeoutSeconds = 60;
    private Integer retryCount = 0;
    private String alarmUserIds = "";
    /** 0=暂停 / 1=运行中 */
    private Integer status = 0;
    private String remark = "";
}
