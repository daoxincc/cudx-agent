package com.cudx.cloud.runtime.enums;

/**
 * 对话思考链（thought_step）节点类型枚举。
 */
public enum ThoughtStepType {

    /** 系统调度、记忆召回、请求签收等系统级步骤。 */
    SYSTEM,

    /** 模型路由与配置加载步骤。 */
    MODEL,

    /** 大模型推理、深度思考与流式回复步骤。 */
    LLM,

    /** 本地知识库与附件混合检索步骤。 */
    RAG,

    /** 联网搜索与网页正文抓取步骤。 */
    WEB,

    /** 外部业务系统接口工具调用步骤。 */
    TOOL,

    /** 企业技能清单查询与规范加载步骤。 */
    SKILL
}
