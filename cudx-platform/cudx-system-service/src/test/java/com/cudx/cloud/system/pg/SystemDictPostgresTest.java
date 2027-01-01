package com.cudx.cloud.system.pg;

import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.system.controller.SystemDictController;
import com.cudx.cloud.system.service.SystemDictService;
import com.cudx.cloud.system.service.impl.SystemDictServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 字典管理接口经事务代理访问真实数据库，核对编码级联和审计字段。 */
@ExtendWith(SystemPostgresEnvAvailableCondition.class)
@SpringBootTest(classes = SystemPgTestApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"cudx.mybatis.p6spy.enabled=false", "spring.cloud.nacos.config.enabled=false",
                "spring.cloud.nacos.discovery.enabled=false", "spring.main.banner-mode=off"})
@Import({SystemDictController.class, SystemDictServiceImpl.class})
@Transactional(rollbackFor = Exception.class)
@Sql("/sql/system-dict.sql")
class SystemDictPostgresTest {
    @Autowired
    private SystemDictController controller;
    @Autowired
    private SystemDictService service;
    @Autowired
    private ObjectMapper mapper;
    private MockMvc mvc;
    private final String tenant = UuidV7Util.nextId().toString();

    /**
     * 复用系统服务的隔离数据源配置。
     *
     * @param registry 测试属性注册器
     */
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        SystemUserDataScopePostgresTest.registerDataSourceProperties(registry);
    }

    /** 校验事务代理并装配控制器。 */
    @BeforeEach
    void setUp() {
        assertTrue(AopUtils.isAopProxy(service));
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    /** 清理本次请求的身份。 */
    @AfterEach
    void cleanUp() {
        UserContextHolder.clear();
    }

    /**
     * 切换操作人，确保登录名与审计编号不同。
     *
     * @param id 操作人编号
     */
    private void login(String id) {
        UserContextHolder.set(new UserContext(id, "operator", tenant, Set.of("ADMIN"), Set.of("*"),
                true, UuidV7Util.nextId().toString(), "ORG1", DataScopeType.ALL, Set.of()));
    }

    /**
     * 改名后旧编码失效，子项保留创建人并记录改名者编号。
     *
     * @throws Exception 请求执行失败
     */
    @Test
    void renamePreservesCreatorAndRecordsEditorId() throws Exception {
        String creator = UuidV7Util.nextId().toString();
        login(creator);
        var response = mvc.perform(post("/system/dicts/types").contentType(MediaType.APPLICATION_JSON).content("""
                {"dictCode":"state","dictName":"状态"}
                """)).andExpect(status().isOk()).andReturn().getResponse();
        String id = mapper.readTree(response.getContentAsByteArray()).required("data").required("id").asString();
        mvc.perform(post("/system/dicts/types/state/items").contentType(MediaType.APPLICATION_JSON).content("""
                {"itemLabel":"启用","itemValue":"enabled"}
                """)).andExpect(status().isOk());
        String editor = UuidV7Util.nextId().toString();
        login(editor);
        mvc.perform(put("/system/dicts/types/{id}", id).contentType(MediaType.APPLICATION_JSON).content("""
                {"dictCode":"state_new","dictName":"新状态"}
                """)).andExpect(status().isOk());

        assertTrue(service.listItems("state", null, null).isEmpty());
        var items = service.listItems("state_new", null, null);
        assertEquals(1, items.size());
        assertEquals(creator, items.getFirst().getCreatedBy());
        assertEquals(editor, items.getFirst().getUpdatedBy());
    }

    /**
     * 新增默认项时，原默认项也应记录本次操作人。
     *
     * @throws Exception 请求执行失败
     */
    @Test
    void replacingDefaultAuditsPreviousItem() throws Exception {
        String creator = UuidV7Util.nextId().toString();
        login(creator);
        mvc.perform(post("/system/dicts/types").contentType(MediaType.APPLICATION_JSON).content("""
                {"dictCode":"priority","dictName":"优先级"}
                """)).andExpect(status().isOk());
        mvc.perform(post("/system/dicts/types/priority/items").contentType(MediaType.APPLICATION_JSON).content("""
                {"itemLabel":"普通","itemValue":"normal","isDefault":true,"sortOrder":1}
                """)).andExpect(status().isOk());
        assertEquals(true, service.listItems("priority", null, null).getFirst().getDefaultItem());

        String editor = UuidV7Util.nextId().toString();
        login(editor);
        mvc.perform(post("/system/dicts/types/priority/items").contentType(MediaType.APPLICATION_JSON).content("""
                {"itemLabel":"高","itemValue":"high","isDefault":true,"sortOrder":2}
                """)).andExpect(status().isOk());
        var items = service.listItems("priority", null, null);
        assertEquals(2, items.size());
        assertEquals("normal", items.getFirst().getItemValue());
        assertEquals(false, items.getFirst().getDefaultItem());
        assertEquals(true, items.getLast().getDefaultItem());
        assertEquals(creator, items.getFirst().getCreatedBy());
        assertEquals(editor, items.getFirst().getUpdatedBy());
    }
}
