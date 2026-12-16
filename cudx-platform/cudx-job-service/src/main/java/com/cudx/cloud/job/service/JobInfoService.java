package com.cudx.cloud.job.service;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.job.dto.ExecutorServiceVO;
import com.cudx.cloud.job.dto.JobInfoQuery;
import com.cudx.cloud.job.dto.JobInfoSaveRequest;
import com.cudx.cloud.job.entity.JobInfoEntity;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 定时任务定义管理业务接口。
 */
public interface JobInfoService {

    /**
     * 分页查询定时任务列表。
     *
     * @param query 查询参数
     * @return 分页结果
     */
    PageResult<JobInfoEntity> page(JobInfoQuery query);

    /**
     * 查询单个定时任务详情。
     *
     * @param id 任务主键
     * @return 任务实体
     */
    JobInfoEntity getById(UUID id);

    /**
     * 新增定时任务。
     *
     * @param request 任务保存请求体
     * @return 新增后的任务实体
     */
    JobInfoEntity create(JobInfoSaveRequest request);

    /**
     * 更新定时任务配置。
     *
     * @param id      任务主键
     * @param request 任务保存请求体
     * @return 更新后的任务实体
     */
    JobInfoEntity update(UUID id, JobInfoSaveRequest request);

    /**
     * 删除定时任务（逻辑删除）。
     *
     * @param id 任务主键
     */
    void delete(UUID id);

    /**
     * 启动定时任务并计算下次触发时间。
     *
     * @param id 任务主键
     * @return 更新后的任务实体
     */
    JobInfoEntity start(UUID id);

    /**
     * 暂停定时任务。
     *
     * @param id 任务主键
     * @return 更新后的任务实体
     */
    JobInfoEntity stop(UUID id);

    /**
     * 手动触发一次定时任务。
     *
     * @param id            任务主键
     * @param overrideParam 临时覆盖参数（可为空）
     * @return 生成的执行日志主键
     */
    UUID triggerOnce(UUID id, String overrideParam);

    /**
     * 预览未来若干次触发时间。
     *
     * @param scheduleType 调度类型
     * @param scheduleConf 调度配置
     * @param count        预览条数
     * @return 未来触发时间列表
     */
    List<OffsetDateTime> previewNextTimes(String scheduleType, String scheduleConf, int count);

    /**
     * 获取 Nacos 在线执行器服务与已注册的处理器清单。
     *
     * @return 执行器服务列表
     */
    List<ExecutorServiceVO> listExecutors();
}
