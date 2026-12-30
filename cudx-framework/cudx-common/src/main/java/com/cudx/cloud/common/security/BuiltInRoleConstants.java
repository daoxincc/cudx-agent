package com.cudx.cloud.common.security;

/**
 * 系统内置核心角色编码与账号常量定义。
 */
public final class BuiltInRoleConstants {

    /** 内置系统管理员角色编码。 */
    public static final String ROLE_ADMIN = "ADMIN";

    /** 内置研发工程师角色编码。 */
    public static final String ROLE_DEVELOPER = "DEVELOPER";

    /** 内置普通访客角色编码。 */
    public static final String ROLE_GUEST = "GUEST";

    /** 机密客户端模式（client_credentials）默认角色编码。 */
    public static final String ROLE_SERVICE_CLIENT = "SERVICE_CLIENT";

    /** 内置系统管理员登录用户名。 */
    public static final String USERNAME_ADMIN = "admin";

    /** 私有构造器，禁止外部实例化 */
    private BuiltInRoleConstants() {
    }
}
