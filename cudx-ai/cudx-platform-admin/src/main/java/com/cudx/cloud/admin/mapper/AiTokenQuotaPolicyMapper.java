package com.cudx.cloud.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.admin.entity.AiTokenQuotaPolicyEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * AI Token 配额规则表数据访问接口。
 */
@Mapper
public interface AiTokenQuotaPolicyMapper extends BaseMapper<AiTokenQuotaPolicyEntity> {
}
