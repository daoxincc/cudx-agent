package com.cudx.cloud.common.mybatis.pg;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cudx.cloud.common.mybatis.handler.PostgresJsonbTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * PostgreSQL Testcontainers 集成测试主实体，覆盖 UUIDv7、多租户、组织数据权限、JSONB、时间戳与状态流转字段。
 */
@Data
@TableName(value = "cudx_tc_suite.pg_test_record", autoResultMap = true)
public class PgTestRecordEntity {

    /** 时间有序 UUIDv7 主键。 */
    @TableId(type = IdType.INPUT)
    private UUID id;

    /** 所属租户 ID。 */
    private String tenantId;

    /** 所属组织 UUID（可空）。 */
    private UUID orgId;

    /** 创建人用户 ID。 */
    private String createdBy;

    /** 记录标题。 */
    private String title;

    /** 状态编码（PENDING / CLAIMED / DONE）。 */
    private String status;

    /** 排序优先级。 */
    private Integer priority;

    /** 重试次数（用于并发局部更新测试）。 */
    private Integer retryCount;

    /** JSONB 扩展负载。 */
    @TableField(typeHandler = PostgresJsonbTypeHandler.class)
    private String payload;

    /** 创建时间（带时区）。 */
    private OffsetDateTime createdAt;

    /** 更新时间（带时区）。 */
    private OffsetDateTime updatedAt;
}
