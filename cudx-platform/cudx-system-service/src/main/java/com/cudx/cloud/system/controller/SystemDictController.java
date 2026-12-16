package com.cudx.cloud.system.controller;

import com.cudx.cloud.api.system.dto.DictItemVO;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.common.security.AuthHeaderConstants;
import com.cudx.cloud.system.dto.DictItemSaveRequest;
import com.cudx.cloud.system.dto.DictTypeQuery;
import com.cudx.cloud.system.dto.DictTypeSaveRequest;
import com.cudx.cloud.system.dto.DictTypeVO;
import com.cudx.cloud.system.entity.SysDictItemEntity;
import com.cudx.cloud.system.service.SystemDictService;
import com.cudx.cloud.system.service.SystemRbacService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 系统管理 — 数据字典管理与业务消费接口。
 */
@Tag(name = "数据字典管理", description = "维护系统字典类型、字典数据项与 Redis 字典缓存，并提供业务端快速查询接口")
@RestController
@RequestMapping("/api/v1/system/dicts")
public class SystemDictController {

    private final SystemDictService dictService;
    private final SystemRbacService rbacService;

    /**
     * 构造数据字典控制器。
     *
     * @param dictService 数据字典服务
     * @param rbacService RBAC 鉴权服务
     */
    public SystemDictController(SystemDictService dictService, SystemRbacService rbacService) {
        this.dictService = dictService;
        this.rbacService = rbacService;
    }

    /**
     * 分页查询字典类型列表。
     *
     * @param rolesHeader 当前用户角色请求头
     * @param query       分页与筛选条件
     * @return 字典类型分页结果
     */
    @Operation(summary = "分页查询字典类型")
    @GetMapping("/types")
    public R<PageResult<DictTypeVO>> pageTypes(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @ModelAttribute DictTypeQuery query
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "menu:system:dicts", "sys:dict:create", "sys:dict:edit", "sys:dict:delete");
        return R.ok(dictService.pageTypes(query));
    }

    /**
     * 新增字典类型。
     *
     * @param rolesHeader 当前用户角色请求头
     * @param request     字典类型保存请求
     * @return 新增后的字典类型视图
     */
    @Operation(summary = "新增字典类型")
    @PostMapping("/types")
    public R<DictTypeVO> createType(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @Valid @RequestBody DictTypeSaveRequest request
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:dict:create");
        return R.ok(dictService.createType(request));
    }

    /**
     * 编辑字典类型。
     *
     * @param rolesHeader 当前用户角色请求头
     * @param id          字典类型主键
     * @param request     字典类型保存请求
     * @return 更新后的字典类型视图
     */
    @Operation(summary = "编辑字典类型")
    @PutMapping("/types/{id}")
    public R<DictTypeVO> updateType(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable("id") UUID id,
            @Valid @RequestBody DictTypeSaveRequest request
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:dict:edit");
        return R.ok(dictService.updateType(id, request));
    }

    /**
     * 级联逻辑删除字典类型及其下属全部字典项。
     *
     * @param rolesHeader 当前用户角色请求头
     * @param id          字典类型主键
     * @return 级联删除的字典项数量
     */
    @Operation(summary = "级联删除字典类型")
    @DeleteMapping("/types/{id}")
    public R<Long> deleteType(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable("id") UUID id
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:dict:delete");
        return R.ok(dictService.deleteTypeCascade(id));
    }

    /**
     * 查询指定字典类型下的字典项列表。
     *
     * @param rolesHeader 当前用户角色请求头
     * @param dictCode    字典类型编码
     * @param keyword     关键字筛选
     * @param status      状态筛选
     * @return 字典项列表
     */
    @Operation(summary = "查询字典项列表")
    @GetMapping("/types/{dictCode}/items")
    public R<List<SysDictItemEntity>> listItems(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable("dictCode") String dictCode,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "status", required = false) String status
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "menu:system:dicts", "sys:dict:create", "sys:dict:edit", "sys:dict:delete");
        return R.ok(dictService.listItems(dictCode, keyword, status));
    }

    /**
     * 新增字典项。
     *
     * @param rolesHeader 当前用户角色请求头
     * @param dictCode    字典类型编码
     * @param request     字典项保存请求
     * @return 新增后的字典项
     */
    @Operation(summary = "新增字典项")
    @PostMapping("/types/{dictCode}/items")
    public R<SysDictItemEntity> createItem(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable("dictCode") String dictCode,
            @Valid @RequestBody DictItemSaveRequest request
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:dict:create");
        return R.ok(dictService.createItem(dictCode, request));
    }

    /**
     * 编辑字典项。
     *
     * @param rolesHeader 当前用户角色请求头
     * @param id          字典项主键
     * @param request     字典项保存请求
     * @return 更新后的字典项
     */
    @Operation(summary = "编辑字典项")
    @PutMapping("/items/{id}")
    public R<SysDictItemEntity> updateItem(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable("id") UUID id,
            @Valid @RequestBody DictItemSaveRequest request
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:dict:edit");
        return R.ok(dictService.updateItem(id, request));
    }

    /**
     * 逻辑删除字典项。
     *
     * @param rolesHeader 当前用户角色请求头
     * @param id          字典项主键
     * @return 统一响应结果
     */
    @Operation(summary = "删除字典项")
    @DeleteMapping("/items/{id}")
    public R<Void> deleteItem(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader,
            @PathVariable("id") UUID id
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:dict:delete");
        dictService.deleteItem(id);
        return R.ok();
    }

    /**
     * 手动刷新当前租户的字典 Redis 缓存。
     *
     * @param rolesHeader 当前用户角色请求头
     * @return 预热的字典类型数量
     */
    @Operation(summary = "刷新字典缓存")
    @PostMapping("/cache/refresh")
    public R<Integer> refreshCache(
            @RequestHeader(value = AuthHeaderConstants.HEADER_USER_ROLES, required = false) String rolesHeader
    ) {
        rbacService.requireAdminOrPermission(rolesHeader, "sys:dict:refresh");
        return R.ok(dictService.refreshCache());
    }

    /**
     * 业务端按字典编码查询启用状态的字典项（任意已登录用户可用，优先走 Redis 缓存）。
     *
     * @param dictCode 字典类型编码
     * @return 启用状态的字典项列表
     */
    @Operation(summary = "查询单个字典启用数据（业务消费端）")
    @GetMapping("/data/{dictCode}")
    public R<List<DictItemVO>> getActiveDictData(@PathVariable("dictCode") String dictCode) {
        return R.ok(dictService.listActiveItems(null, dictCode));
    }

    /**
     * 业务端批量按字典编码查询启用状态的字典项（任意已登录用户可用，减少首屏请求数）。
     *
     * @param codes 逗号分隔的字典类型编码
     * @return 字典编码 -> 字典项列表映射
     */
    @Operation(summary = "批量查询字典启用数据（业务消费端）")
    @GetMapping("/data/batch")
    public R<Map<String, List<DictItemVO>>> batchGetActiveDictData(@RequestParam("codes") String codes) {
        List<String> codeList = StringUtils.hasText(codes)
                ? Arrays.stream(codes.split(",")).map(String::trim).filter(StringUtils::hasText).toList()
                : List.of();
        return R.ok(dictService.batchListActiveItems(null, codeList));
    }
}
