package com.cudx.cloud.system.dto;

import lombok.Data;

import java.util.UUID;

/**
 * 用户管理分页查询参数对象。
 */
@Data
public class UserPageQuery {

    private String keyword;
    private String status;
    private String roleCode;
    private UUID orgId;
    private int pageNum = 1;
    private int pageSize = 10;
}
