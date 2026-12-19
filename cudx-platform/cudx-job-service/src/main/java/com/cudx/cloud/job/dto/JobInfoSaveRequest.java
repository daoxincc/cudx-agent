package com.cudx.cloud.job.dto;

import com.cudx.cloud.api.job.enums.JobBlockStrategy;
import com.cudx.cloud.job.constant.JobStatusConstants;
import com.cudx.cloud.job.enums.JobExecutorType;
import com.cudx.cloud.job.enums.JobMisfireStrategy;
import com.cudx.cloud.job.enums.JobRouteStrategy;
import com.cudx.cloud.job.enums.JobScheduleType;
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
    private String executorType = JobExecutorType.BEAN.name();
    private String serviceName;

    @NotBlank(message = "处理器名称或目标 URL 不能为空")
    private String handlerName;

    private String jobParam = "";
    private String scheduleType = JobScheduleType.CRON.name();

    @NotBlank(message = "调度配置不能为空")
    private String scheduleConf;

    private String routeStrategy = JobRouteStrategy.ROUND_ROBIN.name();
    private String blockStrategy = JobBlockStrategy.DISCARD_LATER.name();
    private String misfireStrategy = JobMisfireStrategy.IGNORE.name();
    private Integer timeoutSeconds = 60;
    private Integer retryCount = 0;
    private String alarmUserIds = "";
    /** 0=暂停 / 1=运行中 */
    private Integer status = JobStatusConstants.STATUS_STOPPED;
    private String remark = "";
}
