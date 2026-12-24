package com.cudx.cloud.common.util;

import cn.hutool.core.bean.copier.CopyOptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CudxBeanUtil} 与 {@link UuidV7Util} 工具类单元测试。
 */
class CudxBeanAndUuidV7UtilTest {

    record SampleRecord(String name, Integer age, String email) {}

    static class SampleTarget {
        private String name;
        private Integer age;
        private String email;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public Integer getAge() {
            return age;
        }

        public void setAge(Integer age) {
            this.age = age;
        }

        public String getEmail() {
            return email;
        }

        public void setEmail(String email) {
            this.email = email;
        }
    }

    @Test
    @DisplayName("CudxBeanUtil 应支持 Java Record 与普通 POJO 属性拷贝及忽略空值选项")
    void copyProperties_recordAndPojo() {
        SampleTarget target = new SampleTarget();
        target.setEmail("keep@example.com");

        CudxBeanUtil.copyProperties(null, target);
        CudxBeanUtil.copyProperties(new SampleRecord("a", 1, "b"), null);

        CudxBeanUtil.copyProperties(new SampleRecord("Alice", 28, null), target, CopyOptions.create().ignoreNullValue());
        assertEquals("Alice", target.getName());
        assertEquals(28, target.getAge());
        assertEquals("keep@example.com", target.getEmail());

        SampleTarget copy2 = new SampleTarget();
        CudxBeanUtil.copyProperties(target, copy2);
        assertEquals("Alice", copy2.getName());
        assertEquals(28, copy2.getAge());
        assertEquals("keep@example.com", copy2.getEmail());
    }

    @Test
    @DisplayName("UuidV7Util 应生成 RFC 9562 版本 7 且同毫秒高并发下严格单调递增")
    void uuidV7_monotonicAndValidVersion() {
        UUID prev = UuidV7Util.nextId();
        assertEquals(7, prev.version());
        assertEquals(2, prev.variant());

        // 连续生成 5000 个以覆盖同毫秒超过 4096 序列进位分支
        for (int i = 0; i < 5000; i++) {
            UUID current = UuidV7Util.nextId();
            assertEquals(7, current.version());
            assertTrue(current.toString().compareTo(prev.toString()) > 0, "UUIDv7 应严格按字典序单调递增");
            prev = current;
        }

        String idStr = UuidV7Util.nextIdString();
        assertNotNull(idStr);
        assertEquals(36, idStr.length());
    }
}
