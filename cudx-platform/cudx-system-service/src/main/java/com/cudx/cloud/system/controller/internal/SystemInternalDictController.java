package com.cudx.cloud.system.controller.internal;

import com.cudx.cloud.api.system.dto.DictItemVO;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.system.service.SystemDictService;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * 内部微服务数据字典查询控制器（仅供内网 {@code @HttpExchange} 调用，网关已禁止外部访问 {@code /api/v1/system/internal/**}）。
 */
@Hidden
@RestController
@RequestMapping("/api/v1/system/internal/dicts")
public class SystemInternalDictController {

    private final SystemDictService dictService;

    /**
     * 构造内部字典查询控制器。
     *
     * @param dictService 数据字典服务
     */
    public SystemInternalDictController(SystemDictService dictService) {
        this.dictService = dictService;
    }

    /**
     * 按字典编码查询启用状态的字典项列表。
     *
     * @param dictCode 字典类型编码
     * @param tenantId 租户标识（可选）
     * @return 字典项列表
     */
    @GetMapping("/{dictCode}")
    public R<List<DictItemVO>> listActiveItems(
            @PathVariable("dictCode") String dictCode,
            @RequestParam(value = "tenantId", required = false) String tenantId
    ) {
        return R.ok(dictService.listActiveItems(tenantId, dictCode));
    }

    /**
     * 批量按字典编码查询启用状态的字典项映射。
     *
     * @param codes    逗号分隔的字典类型编码
     * @param tenantId 租户标识（可选）
     * @return 字典编码 -> 字典项列表映射
     */
    @GetMapping("/batch")
    public R<Map<String, List<DictItemVO>>> batchListActiveItems(
            @RequestParam("codes") String codes,
            @RequestParam(value = "tenantId", required = false) String tenantId
    ) {
        List<String> codeList = StringUtils.hasText(codes)
                ? Arrays.stream(codes.split(",")).map(String::trim).filter(StringUtils::hasText).toList()
                : List.of();
        return R.ok(dictService.batchListActiveItems(tenantId, codeList));
    }
}
