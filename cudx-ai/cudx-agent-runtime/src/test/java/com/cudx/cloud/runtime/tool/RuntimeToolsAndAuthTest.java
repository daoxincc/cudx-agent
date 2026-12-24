package com.cudx.cloud.runtime.tool;

import com.cudx.cloud.api.retrieval.client.RetrievalClient;
import com.cudx.cloud.api.retrieval.dto.CitationItem;
import com.cudx.cloud.api.retrieval.enums.CitationSourceType;
import com.cudx.cloud.api.system.client.SystemRbacClient;
import com.cudx.cloud.api.system.dto.AllowedSkillsPayload;
import com.cudx.cloud.common.api.R;
import com.cudx.cloud.runtime.nacos.NacosAiRegistryClient;
import com.cudx.cloud.runtime.security.RoleSkillAuthClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * {@link NacosSkillTools}、{@link AgentRetrievalTools}、{@link RetrievalToolClient}
 * 与 {@link RoleSkillAuthClient} 单元测试。
 */
@ExtendWith(MockitoExtension.class)
class RuntimeToolsAndAuthTest {

    @Mock
    private NacosAiRegistryClient registryClient;
    @Mock
    private RetrievalClient retrievalClient;
    @Mock
    private SystemRbacClient systemRbacClient;

    @Test
    void shouldEnforceSkillWhitelistInNacosSkillTools() {
        List<Map<String, Object>> steps = new ArrayList<>();
        NacosSkillTools tools = new NacosSkillTools(registryClient, Set.of("allowed-skill"), steps::add);

        when(registryClient.listOnlineSkills()).thenReturn(List.of(
                new NacosAiRegistryClient.SkillSummary("allowed-skill", "合法技能", "public", 1L),
                new NacosAiRegistryClient.SkillSummary("secret-skill", "未授权技能", "public", 1L)
        ));
        String listed = tools.listSkills();
        assertTrue(listed.contains("allowed-skill"));
        assertFalse(listed.contains("secret-skill"));

        // 未授权读取技能与附属资源直接拒绝
        assertTrue(tools.readSkill("secret-skill").contains("无权使用"));
        assertTrue(tools.readSkillResource("secret-skill", "ref.md").contains("无权读取"));

        // 已授权读取成功
        when(registryClient.getSkillDetail("allowed-skill")).thenReturn(
                new NacosAiRegistryClient.SkillDetail("allowed-skill", "# 规范正文", List.of("references/a.md"))
        );
        String detail = tools.readSkill("allowed-skill");
        assertTrue(detail.contains("规范正文"));
        assertTrue(detail.contains("references/a.md"));

        when(registryClient.readSkillResource("allowed-skill", "references/a.md")).thenReturn("参考正文");
        assertEquals("参考正文", tools.readSkillResource("allowed-skill", "references/a.md"));

        // 异常分支
        when(registryClient.getSkillDetail("allowed-skill")).thenThrow(new RuntimeException("io err"));
        assertTrue(tools.readSkill("allowed-skill").contains("失败"));
    }

    @Test
    void shouldExecuteDocToolsWebToolsAndRetrievalToolClient() {
        RetrievalToolClient toolClient = new RetrievalToolClient(retrievalClient);
        UUID kbId = UUID.randomUUID();
        UUID docId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();

        CitationItem docHit = new CitationItem("1", CitationSourceType.DOC, "文档A", "a.pdf", "片段A", 0.9);
        CitationItem webHit = new CitationItem("w1", CitationSourceType.WEB, "网页B", "https://example.com", "摘要B", 0.8);

        when(retrievalClient.searchDocs(any())).thenReturn(R.ok(List.of(docHit)));
        when(retrievalClient.searchWeb(any())).thenReturn(R.ok(List.of(webHit)));
        when(retrievalClient.fetchWeb(any())).thenReturn(R.ok(Map.of("title", "Example", "content", "网页正文内容")));

        List<Map<String, Object>> steps = new ArrayList<>();
        List<CitationItem> citations = new ArrayList<>();

        AgentRetrievalTools.DocTools docTools = new AgentRetrievalTools.DocTools(
                toolClient, List.of(kbId), List.of(docId), sessionId, steps::add, citations::add
        );
        String docOut = docTools.searchDocs("报销标准");
        assertTrue(docOut.contains("文档A"));
        assertEquals(1, citations.size());

        when(retrievalClient.searchDocs(any())).thenReturn(R.ok(List.of()));
        assertTrue(docTools.searchDocs("不存在").contains("未在当前知识库"));
        when(retrievalClient.searchDocs(any())).thenThrow(new RuntimeException("down"));
        assertTrue(docTools.searchDocs("报错").contains("暂不可用"));

        AgentRetrievalTools.WebTools webTools = new AgentRetrievalTools.WebTools(toolClient, steps::add, citations::add);
        assertTrue(webTools.webSearch("Spring AI").contains("网页B"));
        assertTrue(webTools.webFetch("https://example.com").contains("网页正文内容"));

        when(retrievalClient.searchWeb(any())).thenReturn(R.ok(List.of()));
        assertTrue(webTools.webSearch("empty").contains("未找到"));
        when(retrievalClient.searchWeb(any())).thenThrow(new RuntimeException("timeout"));
        assertTrue(webTools.webSearch("err").contains("暂不可用"));
        when(retrievalClient.fetchWeb(any())).thenThrow(new RuntimeException("ssrf"));
        assertTrue(webTools.webFetch("https://bad.test").contains("暂不可用"));
    }

    @Test
    void shouldResolveRoleSkillAccessScopeWithFailClosed() {
        RoleSkillAuthClient authClient = new RoleSkillAuthClient(systemRbacClient);

        assertTrue(authClient.resolveScope(null).allowedSkillNames().isEmpty());
        assertTrue(authClient.resolveScope("  ").allowedSkillNames().isEmpty());

        when(systemRbacClient.resolveAllowedSkills("DEV")).thenReturn(
                R.ok(new AllowedSkillsPayload(List.of("DEV"), false, List.of("code-review", "sql-check")))
        );
        RoleSkillAuthClient.SkillAccessScope scope = authClient.resolveScope(" DEV ");
        assertFalse(scope.isAdmin());
        assertTrue(scope.canUseSkill("code-review"));
        assertFalse(scope.canUseSkill("other"));

        when(systemRbacClient.resolveAllowedSkills("ERR")).thenThrow(new RuntimeException("rpc error"));
        assertTrue(authClient.resolveScope("ERR").allowedSkillNames().isEmpty());
    }
}
