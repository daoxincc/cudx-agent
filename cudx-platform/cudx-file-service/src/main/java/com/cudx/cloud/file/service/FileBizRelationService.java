package com.cudx.cloud.file.service;

import com.cudx.cloud.api.file.dto.FileBizBatchQueryRequest;
import com.cudx.cloud.api.file.dto.FileBizBindRequest;
import com.cudx.cloud.file.dto.FileBizQueryRequest;
import com.cudx.cloud.api.file.dto.FileBizRelationVO;
import com.cudx.cloud.api.file.dto.FileBizUnbindRequest;

import java.util.List;
import java.util.Map;

/**
 * 文件与业务单据关联管理服务接口（面向微服务内部调用）。
 */
public interface FileBizRelationService {

    /**
     * 增量绑定业务单据与文件列表（幂等，已存在关联则跳过）。
     *
     * @param request 绑定请求参数
     * @return 当前槽位下最新的关联文件列表
     */
    List<FileBizRelationVO> bindFiles(FileBizBindRequest request);

    /**
     * 全量替换指定业务单据与槽位下的关联文件（编辑表单保存时调用；传入空列表即清空）。
     *
     * @param request 全量替换请求参数
     * @return 替换后生效的关联文件列表
     */
    List<FileBizRelationVO> replaceFiles(FileBizBindRequest request);

    /**
     * 解绑业务单据与文件的关联关系（支持按指定文件、按槽位或按整条单据解绑）。
     *
     * @param request 解绑请求参数
     * @return 实际删除的关联记录条数
     */
    long unbindFiles(FileBizUnbindRequest request);

    /**
     * 按业务类型与单据 ID 查询关联的文件列表（按 {@code sort_order} 升序）。
     *
     * @param request 查询参数
     * @return 关联文件视图列表
     */
    List<FileBizRelationVO> listByBiz(FileBizQueryRequest request);

    /**
     * 按多个业务单据 ID 批量查询关联文件并按 {@code bizId} 分组返回（消除业务列表页 N+1 调用）。
     *
     * @param request 批量查询参数
     * @return key 为 {@code bizId}、value 为有序关联文件列表的映射
     */
    Map<String, List<FileBizRelationVO>> batchListByBizIds(FileBizBatchQueryRequest request);
}
