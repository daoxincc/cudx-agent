package com.cudx.cloud.retrieval.enums;

import com.cudx.cloud.common.exception.ErrorCode;

/**
 * 知识库与检索评测服务业务错误码枚举（对应 {@code cudx-retrieval-service/src/main/resources/i18n/messages_*.properties}）。
 */
public enum RetrievalErrorCode implements ErrorCode {

    UPLOAD_FILE_REQUIRED(400, "retrieval.doc.upload_file_required", "上传文件不能为空"),
    UPLOAD_FILE_READ_FAILED(400, "retrieval.doc.upload_file_read_failed", "读取上传文件失败: {0}"),
    FILE_OBJECT_ID_REQUIRED(400, "retrieval.doc.file_object_id_required", "fileObjectId 不能为空"),
    FILE_SERVICE_UNAVAILABLE(503, "retrieval.doc.file_service_unavailable", "文件读取服务暂不可用，请稍后重试"),
    FILE_OBJECT_NOT_FOUND(404, "retrieval.doc.file_object_not_found", "关联的原文件不存在或无访问权限"),
    FILE_OBJECT_EMPTY(400, "retrieval.doc.file_object_empty", "关联的原文件内容为空，无法解析"),
    KB_UPLOAD_PERMISSION_REQUIRED(403, "retrieval.kb.upload_permission_required", "缺少知识库文档上传权限（需要 kb:manage 或 kb:create）"),
    USER_CONTEXT_MISSING(401, "retrieval.auth.user_context_missing", "未登录或缺少租户上下文"),
    KB_NOT_FOUND(404, "retrieval.kb.not_found", "知识库不存在或无权访问"),
    KB_ACCESS_DENIED(403, "retrieval.kb.access_denied", "无权访问该知识库"),
    DOC_NOT_FOUND(404, "retrieval.doc.not_found", "文档不存在或无权访问"),
    SESSION_ATTACHMENT_ACCESS_DENIED(403, "retrieval.doc.session_attachment_access_denied", "无权访问其他用户的会话临时附件"),
    SESSION_ATTACHMENT_DELETE_DENIED(403, "retrieval.doc.session_attachment_delete_denied", "无权删除其他用户的会话临时附件"),
    EVAL_DATASET_NAME_AND_KB_REQUIRED(400, "retrieval.eval.dataset_name_and_kb_required", "评测集名称与关联知识库不能为空"),
    EVAL_IMPORT_ITEMS_REQUIRED(400, "retrieval.eval.import_items_required", "导入列表不能为空"),
    EVAL_DATASET_REQUIRED(400, "retrieval.eval.dataset_required", "请选择评测集"),
    EVAL_DATASET_NO_QUERIES(400, "retrieval.eval.dataset_no_queries", "当前评测集暂无 Query 条目，请先导入评测数据"),
    EVAL_REVIEW_REQUEST_REQUIRED(400, "retrieval.eval.review_request_required", "复核请求体不能为空"),
    EVAL_USER_CONTEXT_MISSING(401, "retrieval.eval.user_context_missing", "未获取到当前认证用户上下文"),
    EVAL_KB_NOT_FOUND(404, "retrieval.eval.kb_not_found", "目标知识库不存在或无访问权限"),
    EVAL_DATASET_NOT_FOUND(404, "retrieval.eval.dataset_not_found", "评测集不存在或无访问权限"),
    EVAL_RUN_NOT_FOUND(404, "retrieval.eval.run_not_found", "评测实验不存在或无访问权限"),
    EVAL_RESULT_NOT_FOUND(404, "retrieval.eval.result_not_found", "评测明细不存在或无访问权限"),
    EVAL_ERROR_TYPE_UNSUPPORTED(400, "retrieval.eval.error_type_unsupported", "不支持的归因类型：{0}");

    private final int code;
    private final String messageCode;
    private final String defaultMessage;

    RetrievalErrorCode(int code, String messageCode, String defaultMessage) {
        this.code = code;
        this.messageCode = messageCode;
        this.defaultMessage = defaultMessage;
    }

    @Override
    public int code() {
        return code;
    }

    @Override
    public String messageCode() {
        return messageCode;
    }

    @Override
    public String defaultMessage() {
        return defaultMessage;
    }
}
