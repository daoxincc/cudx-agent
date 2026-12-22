package com.cudx.cloud.gateway.crypto;

import com.cudx.cloud.common.api.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/**
 * 网关传输加密公钥下发端点（免登录公开访问）。
 */
@Tag(name = "传输加密", description = "网关 RSA 传输加密公钥下发")
@RestController
@RequestMapping("/api/v1/crypto")
public class CryptoPublicKeyController {

    private final GatewayRsaKeyManager keyManager;

    /**
     * 构造传输加密公钥控制器。
     *
     * @param keyManager 网关 RSA 密钥对管理器
     */
    public CryptoPublicKeyController(GatewayRsaKeyManager keyManager) {
        this.keyManager = keyManager;
    }

    /**
     * 获取当前活跃的 RSA-2048 传输加密公钥与 {@code kid}。
     *
     * @return 标准统一响应包装的公钥信息
     */
    @Operation(summary = "获取网关传输加密公钥")
    @GetMapping("/public-key")
    public Mono<R<CryptoPublicKeyResponse>> getPublicKey() {
        return keyManager.getPublicKey().map(R::ok);
    }
}
