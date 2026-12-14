package com.cudx.cloud.file.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.file.entity.FileObjectEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 文件元数据 Mapper 接口。
 */
@Mapper
public interface FileObjectMapper extends BaseMapper<FileObjectEntity> {
}
