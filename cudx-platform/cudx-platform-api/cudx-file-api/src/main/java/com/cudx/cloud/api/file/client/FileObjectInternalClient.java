package com.cudx.cloud.api.file.client;

import com.cudx.cloud.api.file.dto.FileObjectVO;
import com.cudx.cloud.common.api.R;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

import java.util.UUID;

/**
 * 文件存储服务（{@code cudx-file-service}）文件对象内部声明式 HTTP 客户端（仅供内网微服务调用）。
 */
@HttpExchange("http://cudx-file-service/api/v1/files/internal/objects")
public interface FileObjectInternalClient {

    /**
     * 查询指定文件的元数据（自动校验同租户隔离）。
     *
     * @param id 文件主键 ID
     * @return 文件元数据
     */
    @GetExchange("/{id}")
    R<FileObjectVO> getFile(@PathVariable("id") UUID id);

    /**
     * 下载指定已就绪文件的完整字节内容（供检索解析等内部微服务直接消费）。
     *
     * @param id 文件主键 ID
     * @return 文件原始字节数组
     */
    @GetExchange("/{id}/bytes")
    byte[] downloadBytes(@PathVariable("id") UUID id);
}
