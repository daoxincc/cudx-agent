package com.cudx.cloud.api.file.client;

import com.cudx.cloud.api.file.dto.FileBizBatchQueryRequest;
import com.cudx.cloud.api.file.dto.FileBizBindRequest;
import com.cudx.cloud.api.file.dto.FileBizRelationVO;
import com.cudx.cloud.api.file.dto.FileBizUnbindRequest;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;
import org.springframework.web.service.annotation.PutExchange;

import java.util.List;
import java.util.Map;

/**
 * 文件存储服务（{@code cudx-file-service}）业务单据关联内部声明式 HTTP 客户端。
 */
@HttpExchange("http://cudx-file-service/api/v1/files/internal/relations")
public interface FileBizRelationClient {

    /**
     * 增量绑定业务单据与文件列表（幂等追加）。
     *
     * @param request 绑定请求参数
     * @return 绑定后该槽位下的关联文件列表
     */
    @PostExchange("/bind")
    R<List<FileBizRelationVO>> bindFiles(@RequestBody FileBizBindRequest request);

    /**
     * 全量替换业务单据指定槽位下的关联文件（适合编辑表单提交）。
     *
     * @param request 全量替换请求参数
     * @return 替换后生效的关联文件列表
     */
    @PutExchange("/replace")
    R<List<FileBizRelationVO>> replaceFiles(@RequestBody FileBizBindRequest request);

    /**
     * 解绑业务单据与文件的关联关系（支持按文件集合、按槽位或按整条单据解绑）。
     *
     * @param request 解绑请求参数
     * @return 实际解绑的关联记录数映射
     */
    @PostExchange("/unbind")
    R<Map<String, Object>> unbindFiles(@RequestBody FileBizUnbindRequest request);

    /**
     * 按业务类型与业务单据 ID 查询关联的文件列表。
     *
     * @param bizType  业务类型编码
     * @param bizId    业务单据 ID
     * @param bizField 可选字段槽位
     * @param tenantId 可选租户 ID
     * @return 关联文件视图列表
     */
    @GetExchange
    R<List<FileBizRelationVO>> listByBiz(
            @RequestParam("bizType") String bizType,
            @RequestParam("bizId") String bizId,
            @RequestParam(value = "bizField", required = false) String bizField,
            @RequestParam(value = "tenantId", required = false) String tenantId
    );

    /**
     * 按多个业务单据 ID 批量查询关联文件（按 {@code bizId} 分组返回，避免列表页 N+1 调用）。
     *
     * @param request 批量查询请求参数
     * @return 按 {@code bizId} 分组的关联文件映射
     */
    @PostExchange("/batch-query")
    R<Map<String, List<FileBizRelationVO>>> batchListByBizIds(@RequestBody FileBizBatchQueryRequest request);
}
