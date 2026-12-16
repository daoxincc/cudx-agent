package com.cudx.cloud.api.system.dto;

/**
 * 字典项轻量化视图对象（供前端业务组件与内部微服务消费）。
 *
 * @param dictCode  所属字典类型编码
 * @param label     展示标签
 * @param value     字典键值
 * @param tagType   Element Plus Tag 样式类型（primary/success/warning/danger/info/空）
 * @param cssClass  自定义样式类
 * @param isDefault 是否默认选项
 * @param sortOrder 排序号
 */
public record DictItemVO(
        String dictCode,
        String label,
        String value,
        String tagType,
        String cssClass,
        boolean isDefault,
        int sortOrder
) {
}
