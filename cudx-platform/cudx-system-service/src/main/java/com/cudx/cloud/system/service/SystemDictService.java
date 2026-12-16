package com.cudx.cloud.system.service;

import com.cudx.cloud.api.system.dto.DictItemVO;
import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.system.dto.DictItemSaveRequest;
import com.cudx.cloud.system.dto.DictTypeQuery;
import com.cudx.cloud.system.dto.DictTypeSaveRequest;
import com.cudx.cloud.system.dto.DictTypeVO;
import com.cudx.cloud.system.entity.SysDictItemEntity;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 系统数据字典管理与缓存查询业务接口。
 */
public interface SystemDictService {

    /**
     * 分页查询字典类型列表。
     *
     * @param query 查询参数
     * @return 字典类型分页结果
     */
    PageResult<DictTypeVO> pageTypes(DictTypeQuery query);

    /**
     * 新增字典类型。
     *
     * @param request 保存请求体
     * @return 新增后的字典类型视图
     */
    DictTypeVO createType(DictTypeSaveRequest request);

    /**
     * 编辑字典类型（若编码变更，自动级联更新所属字典项编码并清理旧缓存）。
     *
     * @param id      字典类型主键
     * @param request 保存请求体
     * @return 更新后的字典类型视图
     */
    DictTypeVO updateType(UUID id, DictTypeSaveRequest request);

    /**
     * 逻辑删除字典类型并级联逻辑删除其下全部字典项（内置字典禁止删除）。
     *
     * @param id 字典类型主键
     * @return 级联删除的字典项数量
     */
    long deleteTypeCascade(UUID id);

    /**
     * 查询指定字典类型下的字典项列表（管理端全量列表，按 sortOrder 升序）。
     *
     * @param dictCode 字典类型编码
     * @param keyword  关键字（标签/键值模糊匹配）
     * @param status   状态筛选
     * @return 字典项列表
     */
    List<SysDictItemEntity> listItems(String dictCode, String keyword, String status);

    /**
     * 新增字典项。
     *
     * @param dictCode 所属字典类型编码
     * @param request  保存请求体
     * @return 新增后的字典项实体
     */
    SysDictItemEntity createItem(String dictCode, DictItemSaveRequest request);

    /**
     * 编辑字典项。
     *
     * @param id      字典项主键
     * @param request 保存请求体
     * @return 更新后的字典项实体
     */
    SysDictItemEntity updateItem(UUID id, DictItemSaveRequest request);

    /**
     * 逻辑删除字典项。
     *
     * @param id 字典项主键
     */
    void deleteItem(UUID id);

    /**
     * 查询指定字典类型下启用状态的字典项（优先读取 Redis 缓存）。
     *
     * @param tenantId 租户 ID（为空时使用当前上下文或默认租户）
     * @param dictCode 字典类型编码
     * @return 启用状态的字典项列表
     */
    List<DictItemVO> listActiveItems(String tenantId, String dictCode);

    /**
     * 批量查询多个字典类型下启用状态的字典项映射。
     *
     * @param tenantId  租户 ID（为空时使用当前上下文或默认租户）
     * @param dictCodes 字典类型编码列表
     * @return 字典编码 -> 字典项列表映射
     */
    Map<String, List<DictItemVO>> batchListActiveItems(String tenantId, List<String> dictCodes);

    /**
     * 刷新当前租户全部字典缓存（清空后按当前启用字典预热）。
     *
     * @return 预热的字典类型数量
     */
    int refreshCache();
}
