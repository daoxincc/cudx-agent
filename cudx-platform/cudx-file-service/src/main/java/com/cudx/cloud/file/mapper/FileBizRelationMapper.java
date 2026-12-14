package com.cudx.cloud.file.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.file.entity.FileBizRelationEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 文件与业务单据关联 Mapper 接口。
 */
@Mapper
public interface FileBizRelationMapper extends BaseMapper<FileBizRelationEntity> {
}
