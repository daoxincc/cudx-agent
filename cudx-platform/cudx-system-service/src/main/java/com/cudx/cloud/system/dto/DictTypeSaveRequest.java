package com.cudx.cloud.system.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 新增或编辑字典类型请求体。
 */
@Data
public class DictTypeSaveRequest {

    @NotBlank(message = "字典编码不能为空")
    private String dictCode;

    @NotBlank(message = "字典名称不能为空")
    private String dictName;

    /** ACTIVE / DISABLED */
    private String status = "ACTIVE";

    private String remark = "";
}
