package com.cudx.cloud.common.mybatis.pg;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * PostgreSQL Testcontainers 集成测试明细实体，用于多表事务原子回滚验证（无物理外键）。
 */
@Data
@TableName("cudx_tc_suite.pg_test_detail")
public class PgTestDetailEntity {

    /** 时间有序 UUIDv7 主键。 */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 关联主记录 UUID。 */
    private UUID recordId;

    /** 所属租户 ID。 */
    private String tenantId;

    /** 明细备注。 */
    private String note;

    /** 创建时间（带时区）。 */
    private OffsetDateTime createdAt;
}
