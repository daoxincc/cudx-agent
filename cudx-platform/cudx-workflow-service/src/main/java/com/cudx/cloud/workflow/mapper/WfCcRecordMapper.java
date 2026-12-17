package com.cudx.cloud.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.workflow.entity.WfCcRecordEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 工作流抄送记录 Mapper 接口。
 */
@Mapper
public interface WfCcRecordMapper extends BaseMapper<WfCcRecordEntity> {
}
