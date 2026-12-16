package com.cudx.cloud.notify.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.notify.entity.NotifyMessageEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 站内信消息主表 Mapper。
 */
@Mapper
public interface NotifyMessageMapper extends BaseMapper<NotifyMessageEntity> {
}
