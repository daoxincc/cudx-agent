package com.cudx.cloud.api.system.client;

import com.cudx.cloud.api.system.dto.DictItemVO;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

import java.util.List;
import java.util.Map;

/**
 * 调用 {@code cudx-system-service} 内部字典查询接口的声明式客户端。
 */
@HttpExchange("http://cudx-system-service/api/v1/system/internal/dicts")
public interface SystemDictClient {

    /**
     * 按字典编码查询启用状态的字典项列表。
     *
     * @param dictCode 字典类型编码
     * @param tenantId 租户标识（可为空，默认 default）
     * @return 字典项列表
     */
    @GetExchange("/{dictCode}")
    R<List<DictItemVO>> listActiveItems(
            @PathVariable("dictCode") String dictCode,
            @RequestParam(value = "tenantId", required = false) String tenantId
    );

    /**
     * 批量按字典编码查询启用状态的字典项映射。
     *
     * @param codes    逗号分隔的字典类型编码
     * @param tenantId 租户标识（可为空，默认 default）
     * @return 字典编码 -> 字典项列表映射
     */
    @GetExchange("/batch")
    R<Map<String, List<DictItemVO>>> batchListActiveItems(
            @RequestParam("codes") String codes,
            @RequestParam(value = "tenantId", required = false) String tenantId
    );
}
