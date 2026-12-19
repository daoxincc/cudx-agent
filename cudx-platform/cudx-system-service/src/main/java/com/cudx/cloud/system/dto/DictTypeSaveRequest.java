package com.cudx.cloud.system.dto;

import com.cudx.cloud.common.enums.EnableStatus;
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
    private String status = EnableStatus.ACTIVE.name();

    private String remark = "";
}
