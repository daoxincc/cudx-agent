package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 开始节点执行器：将发起人信息与表单数据写入上下文 {@code start} 命名空间并推进下游。
 */
@Component
public class StartNodeExecutor implements NodeExecutor {

    @Override
    public WorkflowNodeType supportedType() {
        return WorkflowNodeType.START;
    }

    @Override
    public NodeExecutionResult execute(NodeExecutionContext context) {
        Map<String, Object> startOutput = new LinkedHashMap<>();
        Map<String, Object> pureFormData = new LinkedHashMap<>();
        Object existingStart = context.variables().get("start");
        if (existingStart instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null) {
                    String key = String.valueOf(entry.getKey());
                    startOutput.put(key, entry.getValue());
                    pureFormData.put(key, entry.getValue());
                }
            }
        }
        startOutput.put("starterId", context.instance().getStarterId());
        startOutput.put("starterName", context.instance().getStarterName());
        startOutput.put("title", context.instance().getTitle());
        context.variables().put("start", startOutput);
        // 同步独立纯表单命名空间，兼容存量定义中与 start 元数据同名的表单字段读取（如 {{form.title}}）
        context.variables().put("form", pureFormData);
        return NodeExecutionResult.continueWith(startOutput);
    }
}
