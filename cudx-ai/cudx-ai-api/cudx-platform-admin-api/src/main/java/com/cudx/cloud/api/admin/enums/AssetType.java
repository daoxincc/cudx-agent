package com.cudx.cloud.api.admin.enums;

/**
 * 统一角色资产授权（{@code role_asset_grant}）支持的资产类型枚举。
 */
public enum AssetType {
    /** Agent 应用 */
    AGENT,
    /** 工具定义 */
    TOOL,
    /** MCP 服务端 */
    MCP,
    /** 知识库 */
    KB,
    /** 技能规范 */
    SKILL;

    /**
     * 安全解析资产类型，空或非法值抛出 {@link IllegalArgumentException}。
     *
     * @param raw 原始类型字符串
     * @return 解析后的资产类型枚举
     */
    public static AssetType parseStrict(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("资产类型不能为空");
        }
        return AssetType.valueOf(raw.trim().toUpperCase());
    }
}
