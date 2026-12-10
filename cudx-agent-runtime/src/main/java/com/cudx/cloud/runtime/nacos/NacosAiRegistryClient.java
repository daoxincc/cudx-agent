package com.cudx.cloud.runtime.nacos;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Nacos 3.3 AI Registry 客户端。
 * <p>
 * 直接对接 Nacos 3.3.0 原生 AI 资产治理 API：
 * <ul>
 *     <li><b>Skill Registry</b>：{@code /nacos/v3/client/ai/skills/search}（查询已上线 Skill 清单）与
 *         {@code /nacos/v3/client/ai/skills}（下载 Skill ZIP 包并在内存中提取 {@code SKILL.md} 与附属资源）；</li>
 *     <li><b>Prompt Registry</b>：{@code /nacos/v3/admin/ai/prompt/list} 与详情拉取；</li>
 *     <li><b>MCP Registry</b>：{@code /nacos/v3/admin/ai/mcp/list} 查询已注册的远程 MCP Server 清单。</li>
 * </ul>
 */
@Slf4j
@Service
public class NacosAiRegistryClient {

    /** Skill 摘要信息 */
    public record SkillSummary(String name, String description, String namespaceId, Long updateTime) {}

    /** Skill 完整包解析结果（包含 SKILL.md 正文与附带资源文件列表） */
    public record SkillDetail(String name, String skillMdContent, List<String> resourceFiles) {}

    private final RestClient restClient;
    private final String nacosBaseUrl;
    private final String namespace;
    private final String identityKey;
    private final String identityValue;

    /**
     * 构造 Nacos 3.3 AI Registry 客户端。
     *
     * @param serverAddr    Nacos 服务地址
     * @param namespace     Nacos 命名空间 ID
     * @param identityKey   Nacos 服务端身份鉴权请求头名称
     * @param identityValue Nacos 服务端身份鉴权请求头值
     */
    public NacosAiRegistryClient(
            @Value("${spring.cloud.nacos.server-addr:127.0.0.1:8848}") String serverAddr,
            @Value("${spring.cloud.nacos.discovery.namespace:public}") String namespace,
            @Value("${cudx.nacos.identity-key:cudx_nacos_key}") String identityKey,
            @Value("${cudx.nacos.identity-value:cudx_nacos_val}") String identityValue) {
        this.restClient = RestClient.create();
        String addr = serverAddr.startsWith("http") ? serverAddr : "http://" + serverAddr;
        this.nacosBaseUrl = addr.endsWith("/") ? addr.substring(0, addr.length() - 1) : addr;
        this.namespace = (namespace == null || namespace.isBlank()) ? "public" : namespace;
        this.identityKey = identityKey;
        this.identityValue = identityValue;
    }

    /**
     * 查询当前命名空间下所有已上线（Online）的 Skill 清单（自动翻页拉取全量，避免超过单页 100 条时被截断）。
     */
    @SuppressWarnings("unchecked")
    public List<SkillSummary> listOnlineSkills() {
        try {
            List<SkillSummary> skills = new ArrayList<>();
            Set<String> seenNames = new HashSet<>();
            int pageNo = 1;
            int pageSize = 100;
            int maxPages = 20;

            while (pageNo <= maxPages) {
                String url = UriComponentsBuilder.fromUriString(nacosBaseUrl + "/nacos/v3/client/ai/skills/search")
                        .queryParam("pageNo", pageNo)
                        .queryParam("pageSize", pageSize)
                        .queryParam("namespaceId", namespace)
                        .toUriString();
                Map<String, Object> resp = withAuth(restClient.get().uri(url)).retrieve().body(Map.class);
                List<Map<String, Object>> pageItems = extractPageItems(resp);
                for (Map<String, Object> item : pageItems) {
                    String name = str(item.get("name"));
                    if (name.isBlank() || !seenNames.add(name)) continue;
                    skills.add(new SkillSummary(
                            name,
                            str(item.get("description")),
                            str(item.get("namespaceId")),
                            item.get("updateTime") instanceof Number n ? n.longValue() : null
                    ));
                }

                int pagesAvailable = extractPagesAvailable(resp);
                if (pageItems.size() < pageSize || (pagesAvailable > 0 && pageNo >= pagesAvailable)) {
                    break;
                }
                pageNo++;
            }
            return skills;
        } catch (Exception ex) {
            log.warn("Failed to list online skills: {}", ex.getMessage());
            return List.of();
        }
    }

    /**
     * 从分页响应体中解析总页数。
     *
     * @param resp Nacos 接口返回的原始响应 Map
     * @return 可用总页数；未包含时返回 0
     */
    @SuppressWarnings("unchecked")
    private int extractPagesAvailable(Map<String, Object> resp) {
        if (resp == null) return 0;
        Object data = resp.get("data");
        if (data instanceof Map<?, ?> dataMap) {
            Object pages = dataMap.get("pagesAvailable");
            if (pages instanceof Number n) {
                return n.intValue();
            }
        }
        return 0;
    }

    /**
     * 从 Nacos 3.3 下载指定 Skill 的 ZIP 包并在内存中解析 {@code SKILL.md} 与资源文件清单。
     *
     * @param skillName Skill 名称
     * @return 解析后的 Skill 详情
     */
    public SkillDetail getSkillDetail(String skillName) {
        byte[] zipBytes = downloadSkillZip(skillName);
        if (zipBytes == null || zipBytes.length == 0) {
            throw new IllegalStateException("未找到已上线的技能: " + skillName);
        }
        String skillMd = "";
        List<String> resourceFiles = new ArrayList<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String entryName = entry.getName();
                if (entryName.equalsIgnoreCase("SKILL.md") || entryName.toLowerCase().endsWith("/skill.md")) {
                    skillMd = new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                } else {
                    resourceFiles.add(entryName);
                }
            }
        } catch (Exception ex) {
            throw new IllegalStateException("解析 Skill ZIP 包失败 (" + skillName + "): " + ex.getMessage(), ex);
        }
        return new SkillDetail(skillName, skillMd, resourceFiles);
    }

    /**
     * 读取指定 Skill 包内某个附属资源文件的文本内容（例如 {@code references/guide.md}）。
     */
    public String readSkillResource(String skillName, String resourcePath) {
        byte[] zipBytes = downloadSkillZip(skillName);
        if (zipBytes == null || zipBytes.length == 0) {
            return "未找到 Skill: " + skillName;
        }
        String normalizedTarget = resourcePath.replace("\\", "/");
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String name = entry.getName().replace("\\", "/");
                if (name.equals(normalizedTarget) || name.endsWith("/" + normalizedTarget)) {
                    String text = new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                    return text.length() > 8000 ? text.substring(0, 8000) + "\n...(内容已截断)" : text;
                }
            }
        } catch (Exception ex) {
            return "读取资源失败: " + ex.getMessage();
        }
        return "在 Skill「" + skillName + "」中未找到资源文件: " + resourcePath;
    }

    /**
     * 查询 Nacos 3.3 中已注册的 Prompt 列表。
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> listPrompts() {
        try {
            String url = UriComponentsBuilder.fromUriString(nacosBaseUrl + "/nacos/v3/admin/ai/prompt/list")
                    .queryParam("pageNo", 1)
                    .queryParam("pageSize", 100)
                    .queryParam("namespaceId", namespace)
                    .toUriString();
            Map<String, Object> resp = withAuth(restClient.get().uri(url)).retrieve().body(Map.class);
            return extractPageItems(resp);
        } catch (Exception ex) {
            log.warn("Failed to list Nacos 3.3 prompts: {}", ex.getMessage());
            return List.of();
        }
    }

    /**
     * 按 promptKey 读取 Nacos 3.3 中的 Prompt 模板正文。
     */
    @SuppressWarnings("unchecked")
    public String getPromptTemplate(String promptKey) {
        if (promptKey == null || promptKey.isBlank()) {
            return null;
        }
        try {
            String url = UriComponentsBuilder.fromUriString(nacosBaseUrl + "/nacos/v3/admin/ai/prompt")
                    .queryParam("namespaceId", namespace)
                    .queryParam("promptKey", promptKey)
                    .toUriString();
            Map<String, Object> resp = withAuth(restClient.get().uri(url)).retrieve().body(Map.class);
            if (resp != null && resp.get("data") instanceof Map<?, ?> data) {
                for (String field : List.of("template", "content", "prompt")) {
                    Object v = data.get(field);
                    if (v instanceof String s && !s.isBlank()) {
                        return s;
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("Failed to fetch Nacos prompt '{}': {}", promptKey, ex.getMessage());
        }
        return null;
    }

    /**
     * 查询 Nacos 3.3 MCP Registry 中已注册的 MCP Server 列表。
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> listMcpServers() {
        try {
            String url = UriComponentsBuilder.fromUriString(nacosBaseUrl + "/nacos/v3/admin/ai/mcp/list")
                    .queryParam("pageNo", 1)
                    .queryParam("pageSize", 100)
                    .queryParam("namespaceId", namespace)
                    .toUriString();
            Map<String, Object> resp = withAuth(restClient.get().uri(url)).retrieve().body(Map.class);
            return extractPageItems(resp);
        } catch (Exception ex) {
            log.warn("Failed to list Nacos 3.3 MCP servers: {}", ex.getMessage());
            return List.of();
        }
    }

    /**
     * 从 Nacos 下载指定技能的 ZIP 压缩包原始字节数组。
     *
     * @param skillName 技能名称
     * @return ZIP 文件字节数组
     */
    private byte[] downloadSkillZip(String skillName) {
        String url = UriComponentsBuilder.fromUriString(nacosBaseUrl + "/nacos/v3/client/ai/skills")
                .queryParam("namespaceId", namespace)
                .queryParam("name", skillName)
                .toUriString();
        return withAuth(restClient.get().uri(url)).retrieve().body(byte[].class);
    }

    /**
     * 为 Nacos HTTP 请求附加身份认证请求头。
     *
     * @param spec RestClient 请求头构建器
     * @return 附加鉴权头后的请求构建器
     */
    private RestClient.RequestHeadersSpec<?> withAuth(RestClient.RequestHeadersSpec<?> spec) {
        if (identityKey != null && !identityKey.isBlank() && identityValue != null && !identityValue.isBlank()) {
            return spec.header(identityKey, identityValue);
        }
        return spec;
    }

    /**
     * 从 Nacos 分页响应体中提取 {@code data.pageItems} 列表。
     *
     * @param resp Nacos 接口返回的原始响应 Map
     * @return 当前页的条目列表；无数据时返回空列表
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> extractPageItems(Map<String, Object> resp) {
        if (resp != null && resp.get("data") instanceof Map<?, ?> data
                && data.get("pageItems") instanceof List<?> items) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object item : items) {
                if (item instanceof Map<?, ?> m) {
                    out.add((Map<String, Object>) m);
                }
            }
            return out;
        }
        return List.of();
    }

    /**
     * 将对象安全转换为字符串，null 时返回空字符串。
     *
     * @param o 待转换对象
     * @return 非 null 字符串
     */
    private String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
