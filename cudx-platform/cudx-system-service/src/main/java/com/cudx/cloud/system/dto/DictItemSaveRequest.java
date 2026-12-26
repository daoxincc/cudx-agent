package com.cudx.cloud.system.dto;

import com.cudx.cloud.common.enums.EnableStatus;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.Map;

/**
 * 新增或编辑字典数据项请求体。
 */
@Data
public class DictItemSaveRequest {

    // 字典标签不能为空
    @NotBlank(message = "{system.dict.item_label_required}")
    private String itemLabel;

    /** 多语言标签映射（如 {"en-US": "Active", "ja-JP": "有効"}） */
    private Map<String, String> i18nLabels;

    // 字典键值不能为空
    @NotBlank(message = "{system.dict.item_value_required}")
    private String itemValue;

    /** Element Plus Tag 样式类型：primary / success / warning / danger / info / '' */
    private String tagType = "";

    private String cssClass = "";

    private Boolean isDefault = false;

    private Integer sortOrder = 0;

    /** ACTIVE / DISABLED */
    private String status = EnableStatus.ACTIVE.name();

    private String remark = "";
}
