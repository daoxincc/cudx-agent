package com.cudx.cloud.system.dto;

import com.cudx.cloud.common.enums.EnableStatus;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 新增或编辑字典类型请求体。
 */
@Data
public class DictTypeSaveRequest {

    // 字典编码不能为空
    @NotBlank(message = "{system.dict.code_required}")
    private String dictCode;

    // 字典名称不能为空
    @NotBlank(message = "{system.dict.name_required}")
    private String dictName;

    /** ACTIVE / DISABLED */
    private String status = EnableStatus.ACTIVE.name();

    private String remark = "";
}
