package com.cudx.cloud.file.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cudx.cloud.file.entity.FileObjectEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 文件元数据 Mapper 接口。
 */
@Mapper
public interface FileObjectMapper extends BaseMapper<FileObjectEntity> {

    /**
     * 按底层对象键获取事务级排他咨询锁（事务提交或回滚时自动释放）。
     * <p>
     * 用于串行化秒传引用登记与对象删除/物理清理，防止清理刚完成而秒传写入悬挂引用。
     *
     * @param bucketName 存储桶名
     * @param objectKey  对象键
     * @return 占位返回值
     */
    @Select("SELECT pg_advisory_xact_lock(hashtext('file_obj:' || #{bucketName} || '/' || #{objectKey}))")
    String lockObjectKeyExclusive(@Param("bucketName") String bucketName, @Param("objectKey") String objectKey);
}
