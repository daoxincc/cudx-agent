package com.cudx.cloud.system.enums;

import com.cudx.cloud.common.exception.ErrorCode;

/**
 * 系统管理服务业务错误码枚举（对应 {@code cudx-system-service/src/main/resources/i18n/messages_*.properties}）。
 */
public enum SystemErrorCode implements ErrorCode {

    // ===== 认证、账号与密码 =====
    AUTH_CREDENTIALS_REQUIRED(400, "system.auth.credentials_required", "请输入用户名和密码"),
    AUTH_INVALID_CREDENTIALS(401, "system.auth.invalid_credentials", "用户名或密码错误"),
    AUTH_ACCOUNT_DISABLED(403, "system.auth.account_disabled", "该账号已被禁用，请联系管理员"),
    AUTH_USERNAME_REQUIRED(400, "system.auth.username_required", "用户名不能为空"),
    AUTH_DEMO_ACCOUNT_FORBIDDEN_IN_PROD(403, "system.auth.demo_account_forbidden_in_prod", "生产环境已禁止使用内置演示账号登录，请使用正式分配账号"),
    AUTH_DEMO_PASSWORD_FORBIDDEN_IN_PROD(403, "system.auth.demo_password_forbidden_in_prod", "生产环境禁止使用默认演示密码登录，请先重置为高强度密码"),
    AUTH_NOT_LOGGED_IN(401, "system.auth.not_logged_in", "未登录"),
    AUTH_INVALID_USER_IDENTITY(401, "system.auth.invalid_user_identity", "无效的用户身份"),
    AUTH_USER_NOT_FOUND_OR_DELETED(401, "system.auth.user_not_found_or_deleted", "用户不存在或已删除"),
    AUTH_NEW_PASSWORD_TOO_SHORT(400, "system.auth.new_password_too_short", "新密码长度不能少于 6 位"),
    AUTH_OLD_PASSWORD_INCORRECT(400, "system.auth.old_password_incorrect", "原密码不正确"),
    AUTH_ORG_SWITCH_FORBIDDEN(403, "system.auth.org_switch_forbidden", "无权切换至未任职或已停用的组织"),

    // ===== 用户管理 =====
    USER_NOT_FOUND(404, "system.user.not_found", "用户不存在"),
    USER_USERNAME_INVALID(400, "system.user.username_invalid", "用户名仅支持 3-64 位字母、数字、点、下划线或短横线"),
    USER_INIT_PASSWORD_TOO_SHORT(400, "system.user.init_password_too_short", "初始密码长度不能少于 6 位"),
    USER_NICKNAME_REQUIRED(400, "system.user.nickname_required", "用户昵称不能为空"),
    USER_USERNAME_EXISTS(400, "system.user.username_exists", "用户名已存在: {0}"),
    USER_BUILTIN_ADMIN_DISABLE_FORBIDDEN(400, "system.user.builtin_admin_disable_forbidden", "内置系统管理员账号不可禁用"),
    USER_RESET_PASSWORD_TOO_SHORT(400, "system.user.reset_password_too_short", "重置密码长度不能少于 6 位"),
    USER_BUILTIN_ADMIN_ROLE_REQUIRED(400, "system.user.builtin_admin_role_required", "内置系统管理员账号必须至少保留一条 ADMIN 角色任职"),
    USER_ASSIGNMENT_ORG_REQUIRED(400, "system.user.assignment_org_required", "任职组织不能为空"),
    USER_SELF_DELETE_FORBIDDEN(400, "system.user.self_delete_forbidden", "不能删除当前登录账号"),
    USER_BUILTIN_ADMIN_DELETE_FORBIDDEN(400, "system.user.builtin_admin_delete_forbidden", "内置系统管理员账号不可删除"),
    USER_ORG_NOT_INITIALIZED(400, "system.user.org_not_initialized", "系统尚未初始化组织机构，请先创建组织"),
    USER_ORG_NOT_FOUND(404, "system.user.org_not_found", "组织机构不存在: {0}"),
    USER_MANAGE_SCOPE_DENIED(403, "system.user.manage_scope_denied", "无权操作当前数据权限范围之外的用户"),
    USER_ADMIN_MANAGE_FORBIDDEN(403, "system.user.admin_manage_forbidden", "非管理员无权修改或删除管理员账号"),
    USER_ASSIGN_ROLE_ESCALATION_FORBIDDEN(403, "system.user.assign_role_escalation_forbidden", "无权授予管理员角色或超出自身数据权限范围的角色"),

    // ===== 角色管理 =====
    ROLE_CODE_REQUIRED(400, "system.role.code_required", "角色编码不能为空"),
    ROLE_NAME_REQUIRED(400, "system.role.name_required", "角色名称不能为空"),
    ROLE_CODE_INVALID(400, "system.role.code_invalid", "角色编码仅支持 2-64 位大写字母、数字、下划线或短横线"),
    ROLE_CODE_EXISTS(400, "system.role.code_exists", "角色编码已存在: {0}"),
    ROLE_NOT_FOUND(404, "system.role.not_found", "角色不存在: {0}"),
    ROLE_BUILTIN_ADMIN_SCOPE_LOCKED(400, "system.role.builtin_admin_scope_locked", "内置系统管理员角色的数据权限必须保持为 ALL"),
    ROLE_BUILTIN_ADMIN_DELETE_FORBIDDEN(400, "system.role.builtin_admin_delete_forbidden", "内置系统管理员角色不可删除"),
    ROLE_CUSTOM_ORGS_REQUIRED(400, "system.role.custom_orgs_required", "自定义数据权限至少需要选择一个组织机构"),
    ROLE_CUSTOM_ORG_INVALID(400, "system.role.custom_org_invalid", "所选自定义组织不存在或已停用"),
    ROLE_DATA_SCOPE_INVALID(400, "system.role.data_scope_invalid", "无效的数据权限范围，仅支持 ALL、ORG_AND_CHILD、CUSTOM、ORG、SELF"),
    ROLE_DATA_SCOPE_ESCALATION_FORBIDDEN(403, "system.role.data_scope_escalation_forbidden", "无权配置超出自身数据权限范围或影响范围外组织的角色"),

    // ===== 菜单与权限管理 =====
    MENU_PERM_TYPE_INVALID(400, "system.menu.perm_type_invalid", "仅支持 DIR（目录）、MENU（菜单）、BUTTON（按钮）类型"),
    MENU_PERM_CODE_REQUIRED(400, "system.menu.perm_code_required", "权限标识不能为空"),
    MENU_NAME_REQUIRED(400, "system.menu.name_required", "菜单/按钮名称不能为空"),
    MENU_PERM_CODE_INVALID(400, "system.menu.perm_code_invalid", "权限标识仅支持字母、数字、冒号、下划线或短横线"),
    MENU_PERM_CODE_EXISTS(400, "system.menu.perm_code_exists", "权限标识已存在: {0}"),
    MENU_NOT_FOUND(404, "system.menu.not_found", "菜单或权限节点不存在"),
    MENU_PARENT_SELF_FORBIDDEN(400, "system.menu.parent_self_forbidden", "父级节点不能是自身"),
    MENU_CORE_DELETE_FORBIDDEN(400, "system.menu.core_delete_forbidden", "系统核心菜单不可删除"),
    MENU_INTERNAL_ROUTE_REQUIRED(400, "system.menu.internal_route_required", "内部菜单必须填写路由路径（如 /analytics）"),
    MENU_EXTERNAL_URL_REQUIRED(400, "system.menu.external_url_required", "外链菜单必须填写目标地址（以 http:// 或 https:// 开头）"),
    MENU_EXTERNAL_URL_SCHEME_INVALID(400, "system.menu.external_url_scheme_invalid", "外链地址仅支持 http:// 或 https:// 协议"),

    // ===== 组织机构管理 =====
    ORG_CODE_REQUIRED(400, "system.org.code_required", "机构编码不能为空"),
    ORG_NAME_REQUIRED(400, "system.org.name_required", "机构名称不能为空"),
    ORG_CODE_EXISTS(409, "system.org.code_exists", "机构编码已存在: {0}"),
    ORG_PARENT_NOT_FOUND(404, "system.org.parent_not_found", "上级机构不存在"),
    ORG_NOT_FOUND(404, "system.org.not_found", "组织机构不存在"),
    ORG_PARENT_SELF_FORBIDDEN(400, "system.org.parent_self_forbidden", "上级机构不能选择自身"),
    ORG_PARENT_DESCENDANT_FORBIDDEN(400, "system.org.parent_descendant_forbidden", "上级机构不能选择自身的下级机构"),

    // ===== 数据字典管理 =====
    DICT_CODE_REQUIRED(400, "system.dict.code_required", "字典编码不能为空"),
    DICT_NAME_REQUIRED(400, "system.dict.name_required", "字典名称不能为空"),
    DICT_CODE_EXISTS(400, "system.dict.code_exists", "字典编码已存在：{0}"),
    DICT_TYPE_NOT_FOUND(404, "system.dict.type_not_found", "字典类型不存在"),
    DICT_TYPE_NOT_FOUND_BY_CODE(404, "system.dict.type_not_found_by_code", "字典类型不存在：{0}"),
    DICT_BUILTIN_RENAME_FORBIDDEN(400, "system.dict.builtin_rename_forbidden", "系统内置字典禁止修改字典编码"),
    DICT_BUILTIN_DELETE_FORBIDDEN(400, "system.dict.builtin_delete_forbidden", "系统内置字典禁止删除：{0}"),
    DICT_ITEM_LABEL_REQUIRED(400, "system.dict.item_label_required", "字典标签不能为空"),
    DICT_ITEM_VALUE_REQUIRED(400, "system.dict.item_value_required", "字典键值不能为空"),
    DICT_ITEM_VALUE_EXISTS(400, "system.dict.item_value_exists", "当前字典下已存在相同键值：{0}"),
    DICT_ITEM_NOT_FOUND(404, "system.dict.item_not_found", "字典项不存在"),
    DICT_STATUS_INVALID(400, "system.dict.status_invalid", "无效的字典状态：{0}");

    private final int code;
    private final String messageCode;
    private final String defaultMessage;

    SystemErrorCode(int code, String messageCode, String defaultMessage) {
        this.code = code;
        this.messageCode = messageCode;
        this.defaultMessage = defaultMessage;
    }

    @Override
    public int code() {
        return code;
    }

    @Override
    public String messageCode() {
        return messageCode;
    }

    @Override
    public String defaultMessage() {
        return defaultMessage;
    }
}
