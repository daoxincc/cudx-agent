package com.cudx.cloud.workflow.engine.executor;

import com.cudx.cloud.api.workflow.enums.WorkflowNodeType;
import com.cudx.cloud.workflow.engine.NodeExecutionContext;
import com.cudx.cloud.workflow.engine.NodeExecutionResult;
import com.cudx.cloud.workflow.engine.NodeExecutor;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 结束节点执行器：标记流程实例正常完成。
 */
@Component
public class EndNodeExecutor implements NodeExecutor {

    @Override
    public WorkflowNodeType supportedType() {
        return WorkflowNodeType.END;
    }

    @Override
    public NodeExecutionResult execute(NodeExecutionContext context) {
        return NodeExecutionResult.completeWorkflow(Map.of(
                "completed", true,
                "instanceId", context.instance().getId().toString()
        ));
    }
}
