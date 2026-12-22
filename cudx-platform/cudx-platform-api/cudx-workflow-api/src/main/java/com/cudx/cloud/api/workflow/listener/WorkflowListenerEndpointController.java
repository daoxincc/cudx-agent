package com.cudx.cloud.api.workflow.listener;

import com.cudx.cloud.common.api.R;
import io.swagger.v3.oas.annotations.Hidden;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作流业务监听器服务端自动暴露的内部控制器（网关已屏蔽外部直连）。
 * <p>
 * 任意业务微服务引入 {@code cudx-workflow-api} 并注册 {@link WorkflowEventListener} Bean 后自动生效。
 */
@Hidden
@RestController
@RequestMapping("/workflow-listener")
public class WorkflowListenerEndpointController {

    private static final Logger log = LoggerFactory.getLogger(WorkflowListenerEndpointController.class);

    private final Map<String, WorkflowEventListener> listenerMap = new LinkedHashMap<>();
    private final List<WorkflowListenerHandlerMeta> handlerMetas = new ArrayList<>();

    public WorkflowListenerEndpointController(List<WorkflowEventListener> listeners) {
        if (listeners != null) {
            for (WorkflowEventListener listener : listeners) {
                WorkflowListener ann = AnnotationUtils.findAnnotation(listener.getClass(), WorkflowListener.class);
                if (ann == null || ann.code().isBlank()) {
                    continue;
                }
                String code = ann.code().trim();
                listenerMap.put(code, listener);
                handlerMetas.add(new WorkflowListenerHandlerMeta(code, ann.name(), ann.description()));
            }
            handlerMetas.sort(Comparator.comparing(WorkflowListenerHandlerMeta::code));
        }
    }

    /**
     * 列出本服务注册的全部工作流事件监听器元数据。
     *
     * @return 监听器元数据列表
     */
    @GetMapping("/handlers")
    public R<List<WorkflowListenerHandlerMeta>> listHandlers() {
        return R.ok(handlerMetas);
    }

    /**
     * 接收工作流引擎触发的事件回调并执行对应监听器。
     *
     * @param handlerCode 监听器编码
     * @param event       事件载荷
     * @return 监听器执行结果
     */
    @PostMapping("/invoke")
    public R<WorkflowListenerResult> invoke(
            @RequestParam("handlerCode") String handlerCode,
            @RequestBody WorkflowListenerEvent event
    ) {
        WorkflowEventListener listener = listenerMap.get(handlerCode);
        if (listener == null) {
            return R.ok(WorkflowListenerResult.fail("未在目标服务中找到工作流监听器: " + handlerCode));
        }
        try {
            WorkflowListenerResult result = listener.onEvent(event);
            return R.ok(result != null ? result : WorkflowListenerResult.ok());
        } catch (Exception ex) {
            log.warn("Workflow listener '{}' execution threw exception: {}", handlerCode, ex.getMessage(), ex);
            return R.ok(WorkflowListenerResult.fail(ex.getMessage() != null ? ex.getMessage() : "监听器执行异常"));
        }
    }
}
