package com.cudx.cloud.notify.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.notify.entity.NotifyRecipientEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 站内信收件箱关联表 Mapper。
 */
@Mapper
public interface NotifyRecipientMapper extends BaseMapper<NotifyRecipientEntity> {
}
