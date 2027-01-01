package com.cudx.cloud.system.pg;

import com.cudx.cloud.common.exception.BusinessException;
import com.cudx.cloud.common.security.DataScopeType;
import com.cudx.cloud.common.security.UserContext;
import com.cudx.cloud.common.security.UserContextHolder;
import com.cudx.cloud.common.util.UuidV7Util;
import com.cudx.cloud.system.controller.SystemDictController;
import com.cudx.cloud.system.dto.DictItemSaveRequest;
import com.cudx.cloud.system.dto.DictTypeSaveRequest;
import com.cudx.cloud.system.entity.SysDictItemEntity;
import com.cudx.cloud.system.enums.SystemErrorCode;
import com.cudx.cloud.system.service.SystemDictService;
import com.cudx.cloud.system.service.impl.SystemDictServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.awaitility.Awaitility.await;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
    @Autowired
    private TransactionTemplate transactions;
    @Autowired
    private JdbcTemplate jdbc;
    @MockitoBean(answers = Answers.RETURNS_DEEP_STUBS)
    private StringRedisTemplate cache;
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

    /**
     * 两个独立事务写入同一字典，首个事务未提交时第二个事务开始设置默认项。
     *
     * @throws Exception 并发请求失败
     */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentDefaultItemsLeaveOneWinner() throws Exception {
        verifyDefaultRace(false);
    }

    /**
     * 并发将两个普通项设为默认项，只有后提交者保留默认标记。
     *
     * @throws Exception 并发请求失败
     */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentDefaultUpdatesLeaveOneWinner() throws Exception {
        verifyDefaultRace(true);
    }

    /**
     * 验证两个事务提交后默认项唯一。
     *
     * @param editing 是否编辑已有项
     * @throws Exception 并发请求失败
     */
    private void verifyDefaultRace(boolean editing) throws Exception {
        createPriorityType();
        try {
            race(prepareWrite("first", editing), prepareWrite("second", editing));
            var items = service.listItems("priority", null, null);
            assertEquals(2, items.size());
            var defaults = items.stream().filter(SysDictItemEntity::getDefaultItem).toList();
            assertEquals(1, defaults.size());
            assertEquals("second", defaults.getFirst().getItemValue());
        } finally {
            cleanTenant();
        }
    }

    /**
     * 目标项在切换期间被删除时应拒绝编辑，并回滚对旧默认项的清理。
     */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void deletedTargetDoesNotClearPreviousDefault() {
        createPriorityType();
        try {
            prepareWrite("old", false).run();
            var update = prepareWrite("new", true);
            var id = service.listItems("priority", null, null).stream()
                    .filter(item -> "new".equals(item.getItemValue())).findFirst().orElseThrow().getId();
            var failure = assertThrows(ExecutionException.class, () -> race(() -> service.deleteItem(id), update));
            var error = assertInstanceOf(BusinessException.class, failure.getCause());
            assertEquals(SystemErrorCode.DICT_ITEM_NOT_FOUND.messageCode(), error.getMessageKey());
            var remaining = service.listItems("priority", null, null);
            assertEquals(1, remaining.size());
            assertEquals("old", remaining.getFirst().getItemValue());
            assertEquals(true, remaining.getFirst().getDefaultItem());
        } finally {
            cleanTenant();
        }
    }

    /**
     * 后提交的请求省略翻译时，保留并发写入的翻译和本次变更的标签。
     *
     * @throws Exception 并发写入失败
     */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void omittedTranslationsPreserveConcurrentEdit() throws Exception {
        createPriorityType();
        try {
            prepareWrite("high", false).run();
            var id = service.listItems("priority", null, null).getFirst().getId();
            var translation = new DictItemSaveRequest();
            translation.setItemValue("high");
            translation.setItemLabel("高");
            translation.setI18nLabels(Map.of("en-US", "High"));
            var label = new DictItemSaveRequest();
            label.setItemValue("high");
            label.setItemLabel("高优先级");
            race(() -> service.updateItem(id, translation), () -> service.updateItem(id, label));
            var saved = service.listItems("priority", null, null).getFirst();
            assertEquals("高优先级", saved.getItemLabel());
            assertEquals("High", mapper.readTree(saved.getI18nLabels()).path("en-US").asString());
        } finally {
            cleanTenant();
        }
    }

    /** 创建当前测试租户的字典。 */
    private void createPriorityType() {
        login(UuidV7Util.nextId().toString());
        var type = new DictTypeSaveRequest();
        type.setDictCode("priority");
        type.setDictName("优先级");
        service.createType(type);
    }

    /** 独立事务已提交，仅清理本测试随机租户的数据。 */
    private void cleanTenant() {
        jdbc.update("DELETE FROM system_admin.sys_dict_item WHERE tenant_id = ?", tenant);
        jdbc.update("DELETE FROM system_admin.sys_dict_type WHERE tenant_id = ?", tenant);
    }

    /**
     * 在首个事务提交前发起第二个事务并等待竞争结果。
     *
     * @param firstWrite 首次写入
     * @param secondWrite 并发写入
     * @throws Exception 并发执行失败
     */
    private void race(Runnable firstWrite, Runnable secondWrite) throws Exception {
        var pid = new AtomicInteger();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var second = transactions.execute(status -> {
                firstWrite.run();
                var result = executor.submit(UserContextHolder.wrap(() ->
                        transactions.executeWithoutResult(other -> {
                            pid.set(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                            secondWrite.run();
                        })));
                // 等待对方完成或确实被本事务阻塞，避免依赖线程调度速度。
                await().pollInSameThread().atMost(Duration.ofSeconds(10)).until(() -> result.isDone()
                        || pid.get() > 0 && Boolean.TRUE.equals(jdbc.queryForObject(
                                "SELECT pg_backend_pid() = ANY(pg_blocking_pids(?))", Boolean.class, pid.get())));
                return result;
            });
            second.get(10, TimeUnit.SECONDS);
        }
    }

    /**
     * 准备默认项写操作，编辑场景先提交普通项。
     *
     * @param value 字典值
     * @param editing 是否编辑已有项
     * @return 在独立事务内执行的写操作
     */
    private Runnable prepareWrite(String value, boolean editing) {
        var request = new DictItemSaveRequest();
        request.setItemLabel(value);
        request.setItemValue(value);
        request.setIsDefault(!editing);
        if (!editing) {
            return () -> service.createItem("priority", request);
        }
        var id = service.createItem("priority", request).getId();
        request.setIsDefault(true);
        return () -> service.updateItem(id, request);
    }
}
