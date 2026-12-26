package com.cudx.cloud.common.util;

import com.cudx.cloud.common.constant.TenantConstants;
import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link JsonSupport} 与 {@link UserContextHolder} 快捷方法单元测试。
 */
class JsonSupportTest {

    private final JsonMapper jsonMapper = new JsonMapper();

    private record SamplePayload(String name, int count) {
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    @Test
    void shouldSerializeAndFallbackGracefully() {
        assertEquals("{}", JsonSupport.toJson(jsonMapper, null));
        assertEquals("[]", JsonSupport.toJson(jsonMapper, null, "[]"));
        assertEquals("{\"k\":\"v\"}", JsonSupport.toJson(jsonMapper, Map.of("k", "v")));
    }

    @Test
    void shouldReadMapAndListsWithSafeFallbacks() {
        assertTrue(JsonSupport.readMap(jsonMapper, null).isEmpty());
        assertTrue(JsonSupport.readMap(jsonMapper, "{broken").isEmpty());
        assertEquals("ok", JsonSupport.readMap(jsonMapper, "{\"status\":\"ok\"}").get("status"));

        assertTrue(JsonSupport.readStringList(jsonMapper, "  ").isEmpty());
        assertEquals(List.of("a", "b"), JsonSupport.readStringList(jsonMapper, "[\"a\",\"b\"]"));

        List<SamplePayload> items = JsonSupport.readList(
                jsonMapper,
                "[{\"name\":\"demo\",\"count\":3}]",
                new TypeReference<>() {
                });
        assertEquals(1, items.size());
        assertEquals("demo", items.getFirst().name());
        assertTrue(JsonSupport.readList(jsonMapper, "{bad", new TypeReference<List<SamplePayload>>() {
        }).isEmpty());
    }

    @Test
    void shouldReadObjectWithFallback() {
        SamplePayload fallback = new SamplePayload("default", 0);
        assertEquals(fallback, JsonSupport.readObject(jsonMapper, "", SamplePayload.class, fallback));
        assertEquals(fallback, JsonSupport.readObject(jsonMapper, "{bad", SamplePayload.class, fallback));
        SamplePayload parsed = JsonSupport.readObject(
                jsonMapper, "{\"name\":\"hit\",\"count\":7}", SamplePayload.class, fallback);
        assertEquals("hit", parsed.name());
        assertEquals(7, parsed.count());
    }

    @Test
    void shouldResolveTenantAndRequireUserFromHolder() {
        assertEquals(TenantConstants.DEFAULT_TENANT, UserContextHolder.tenantIdOrDefault());
        assertThrows(BusinessException.class, UserContextHolder::requireUser);
        assertThrows(BusinessException.class, UserContextHolder::requireTenantId);

        UserContextHolder.set(new UserContext(
                "u1", "alice", "tenant-a", Set.of(), Set.of(), false));
        assertEquals("alice", UserContextHolder.requireUser().username());
        assertEquals("tenant-a", UserContextHolder.requireTenantId());
        assertEquals("tenant-a", UserContextHolder.tenantIdOrDefault());

        UserContextHolder.set(new UserContext(
                "u2", "bob", " ", Set.of(), Set.of(), false));
        assertThrows(BusinessException.class, UserContextHolder::requireTenantId);
        assertEquals(TenantConstants.DEFAULT_TENANT, UserContextHolder.tenantIdOrDefault());
    }
}
