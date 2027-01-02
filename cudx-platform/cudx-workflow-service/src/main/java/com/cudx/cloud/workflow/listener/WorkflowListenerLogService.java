package com.cudx.cloud.workflow.listener;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cudx.cloud.workflow.entity.WfListenerLogEntity;
import com.cudx.cloud.workflow.mapper.WfListenerLogMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 工作流监听日志独立事务写入服务（确保同步监听 BLOCK 阻断回滚主事务时，失败日志依然留存可查）。
 */
@Service
public class WorkflowListenerLogService {

    private final WfListenerLogMapper logMapper;

    public WorkflowListenerLogService(WfListenerLogMapper logMapper) {
        this.logMapper = logMapper;
    }

    /**
     * 使用独立新事务保存监听执行日志。
     *
     * @param logEntity 日志实体
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void saveInNewTransaction(WfListenerLogEntity logEntity) {
        logMapper.insert(logEntity);
    }

    /**
     * 使用独立新事务更新监听日志（如重试次数与最新状态）。
     *
     * @param logEntity 日志实体
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void updateInNewTransaction(WfListenerLogEntity logEntity) {
        // 只写执行结果和重试信息，事件归属与目标配置由首次插入确定。
        logMapper.update(new LambdaUpdateWrapper<WfListenerLogEntity>()
                .eq(WfListenerLogEntity::getId, logEntity.getId())
                .set(WfListenerLogEntity::getStatus, logEntity.getStatus())
                .set(logEntity.getRequestPayload() != null, WfListenerLogEntity::getRequestPayload, logEntity.getRequestPayload())
                .set(logEntity.getResponsePayload() != null, WfListenerLogEntity::getResponsePayload, logEntity.getResponsePayload())
                .set(logEntity.getErrorMessage() != null, WfListenerLogEntity::getErrorMessage, logEntity.getErrorMessage())
                .set(logEntity.getDurationMs() != null, WfListenerLogEntity::getDurationMs, logEntity.getDurationMs())
                .set(logEntity.getRetryCount() != null, WfListenerLogEntity::getRetryCount, logEntity.getRetryCount()));
    }
}
