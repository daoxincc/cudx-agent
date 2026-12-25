package com.cudx.cloud.file.service;

import com.cudx.cloud.common.api.PageResult;
import com.cudx.cloud.file.dto.FileDownloadStream;
import com.cudx.cloud.api.file.dto.FileObjectVO;
import com.cudx.cloud.file.dto.FileQuery;
import com.cudx.cloud.file.dto.FileShareLinkResponse;
import com.cudx.cloud.file.dto.FileUploadCommand;
import com.cudx.cloud.file.dto.PresignDownloadResponse;
import com.cudx.cloud.file.dto.PresignUploadRequest;
import com.cudx.cloud.file.dto.PresignUploadResponse;
import org.springframework.web.multipart.MultipartFile;

import java.util.UUID;

/**
 * 统一对象存储文件业务服务接口。
 */
public interface FileStorageService {

    /**
     * 通过服务端中转上传文件至 MinIO 并保存元数据。
     *
     * @param file    待上传文件
     * @param command 业务分类、访问级别等附加参数
     * @return 已落库的文件元数据视图
     */
    FileObjectVO upload(MultipartFile file, FileUploadCommand command);

    /**
     * 申请 MinIO 预签名 PUT 直传地址（支持同租户 SHA-256 秒传命中）。
     *
     * @param request 预签名上传申请参数
     * @return 预签名上传响应（含文件 ID 与直传 URL）
     */
    PresignUploadResponse createPresignedUpload(PresignUploadRequest request);

    /**
     * 确认前端预签名直传完成：校验 MinIO 对象已存在并更新元数据为就绪状态。
     *
     * @param fileId 文件主键 ID
     * @return 更新后的文件元数据视图
     */
    FileObjectVO confirmPresignedUpload(UUID fileId);

    /**
     * 生成指定文件的 MinIO 临时 GET 预签名下载/预览链接。
     *
     * @param fileId        文件主键 ID
     * @param expirySeconds 自定义过期时长（秒，可选）
     * @return 预签名下载链接响应
     */
    PresignDownloadResponse getPresignedDownloadUrl(UUID fileId, Integer expirySeconds);

    /**
     * 生成指定文件的同源临时分享链接（基于 Redis 短期高熵票据，不暴露底层对象存储地址）。
     *
     * @param fileId        文件主键 ID
     * @param expirySeconds 自定义过期时长（秒，可选，默认 900 秒）
     * @return 同源临时分享链接响应
     */
    FileShareLinkResponse createShareLink(UUID fileId, Integer expirySeconds);

    /**
     * 通过短期分享票据免登录流式读取文件对象。
     *
     * @param ticket 短期分享票据
     * @return 文件下载流封装对象
     */
    FileDownloadStream downloadSharedStream(String ticket);

    /**
     * 通过服务端流式读取文件对象（需登录并校验租户归属）。
     *
     * @param fileId 文件主键 ID
     * @return 文件下载流封装对象
     */
    FileDownloadStream downloadStream(UUID fileId);

    /**
     * 免登录流式读取公开级别（{@code PUBLIC}）的文件对象。
     *
     * @param fileId 文件主键 ID
     * @return 文件下载流封装对象
     */
    FileDownloadStream downloadPublicStream(UUID fileId);

    /**
     * 分页检索当前租户下的文件元数据列表。
     *
     * @param query 分页与过滤条件
     * @return 文件分页结果
     */
    PageResult<FileObjectVO> pageFiles(FileQuery query);

    /**
     * 查询单个文件元数据详情。
     *
     * @param fileId 文件主键 ID
     * @return 文件元数据视图
     */
    FileObjectVO getFile(UUID fileId);

    /**
     * 逻辑删除文件元数据，并在无其他引用时同步清理 MinIO 底层对象。
     *
     * @param fileId 文件主键 ID
     */
    void deleteFile(UUID fileId);
}
