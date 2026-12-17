package com.cudx.cloud.file.controller.internal;

import com.cudx.cloud.common.api.R;
import com.cudx.cloud.api.file.dto.FileBizBatchQueryRequest;
import com.cudx.cloud.api.file.dto.FileBizBindRequest;
import com.cudx.cloud.file.dto.FileBizQueryRequest;
import com.cudx.cloud.api.file.dto.FileBizRelationVO;
import com.cudx.cloud.api.file.dto.FileBizUnbindRequest;
import com.cudx.cloud.file.service.FileBizRelationService;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 文件与业务单据关联内部接口控制器（仅供微服务内网 {@code @HttpExchange} 调用，网关已禁止外部直访 {@code /api/v1/files/internal/**}）。
 */
@Hidden
@RestController
@RequestMapping("/api/v1/files/internal/relations")
public class FileInternalController {

    private final FileBizRelationService relationService;

    /**
     * 构造方法，注入文件业务关联服务。
     *
     * @param relationService 文件业务关联服务
     */
    public FileInternalController(FileBizRelationService relationService) {
        this.relationService = relationService;
    }

    /**
     * 增量绑定业务单据与文件列表（幂等追加）。
     *
     * @param request 绑定请求参数
     * @return 绑定后该槽位下的关联文件列表
     */
    @PostMapping("/bind")
    public R<List<FileBizRelationVO>> bindFiles(@RequestBody FileBizBindRequest request) {
        return R.ok(relationService.bindFiles(request));
    }

    /**
     * 全量替换业务单据指定槽位下的关联文件（适合编辑表单提交）。
     *
     * @param request 全量替换请求参数
     * @return 替换后生效的关联文件列表
     */
    @PutMapping("/replace")
    public R<List<FileBizRelationVO>> replaceFiles(@RequestBody FileBizBindRequest request) {
        return R.ok(relationService.replaceFiles(request));
    }

    /**
     * 解绑业务单据与文件的关联关系（支持按文件集合、按槽位或按整条单据解绑）。
     *
     * @param request 解绑请求参数
     * @return 实际解绑的关联记录数
     */
    @PostMapping("/unbind")
    public R<Map<String, Object>> unbindFiles(@RequestBody FileBizUnbindRequest request) {
        long removed = relationService.unbindFiles(request);
        return R.ok(Map.of("removedCount", removed));
    }

    /**
     * 按业务类型与业务单据 ID 查询关联的文件列表。
     *
     * @param bizType  业务类型编码
     * @param bizId    业务单据 ID
     * @param bizField 可选字段槽位
     * @param tenantId 可选租户 ID
     * @return 关联文件视图列表
     */
    @GetMapping
    public R<List<FileBizRelationVO>> listByBiz(
            @RequestParam("bizType") String bizType,
            @RequestParam("bizId") String bizId,
            @RequestParam(value = "bizField", required = false) String bizField,
            @RequestParam(value = "tenantId", required = false) String tenantId
    ) {
        return R.ok(relationService.listByBiz(new FileBizQueryRequest(tenantId, bizType, bizId, bizField)));
    }

    /**
     * 按多个业务单据 ID 批量查询关联文件（按 {@code bizId} 分组返回，避免列表页 N+1 调用）。
     *
     * @param request 批量查询请求参数
     * @return 按 {@code bizId} 分组的关联文件映射
     */
    @PostMapping("/batch-query")
    public R<Map<String, List<FileBizRelationVO>>> batchListByBizIds(
            @RequestBody FileBizBatchQueryRequest request
    ) {
        return R.ok(relationService.batchListByBizIds(request));
    }
}
