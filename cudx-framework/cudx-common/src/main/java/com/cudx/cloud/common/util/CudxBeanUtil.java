package com.cudx.cloud.common.util;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.bean.copier.CopyOptions;

import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 兼容 Java 21 {@code record} 与标准 JavaBean 的属性拷贝工具类。
 * <p>
 * Hutool 5.x {@link BeanUtil#copyProperties} 仅扫描 {@code getXxx/isXxx} 标准 Getter，
 * 无法读取 Java {@code record} 的无前缀组件访问器，因此本工具在源对象为 {@code record} 时，
 * 通过 {@link Class#getRecordComponents()} 提取组件值后交由 {@link BeanUtil#fillBeanWithMap} 完成映射。
 */
public final class CudxBeanUtil {

    /**
     * 私有构造方法，禁止外部实例化工具类。
     */
    private CudxBeanUtil() {
    }

    /**
     * 将源对象（支持 Java {@code record} 与普通 POJO）属性拷贝至目标对象。
     *
     * @param source 源对象
     * @param target 目标对象
     */
    public static void copyProperties(Object source, Object target) {
        copyProperties(source, target, CopyOptions.create());
    }

    /**
     * 按指定拷贝选项将源对象（支持 Java {@code record} 与普通 POJO）属性拷贝至目标对象。
     *
     * @param source      源对象
     * @param target      目标对象
     * @param copyOptions Hutool 拷贝选项（如忽略空值、忽略指定字段等）
     */
    public static void copyProperties(Object source, Object target, CopyOptions copyOptions) {
        if (source == null || target == null) {
            return;
        }
        CopyOptions options = copyOptions != null ? copyOptions : CopyOptions.create();
        Class<?> sourceClass = source.getClass();
        if (sourceClass.isRecord()) {
            RecordComponent[] components = sourceClass.getRecordComponents();
            Map<String, Object> valueMap = new LinkedHashMap<>(components.length);
            for (RecordComponent component : components) {
                Method accessor = component.getAccessor();
                accessor.trySetAccessible();
                try {
                    valueMap.put(component.getName(), accessor.invoke(source));
                } catch (ReflectiveOperationException ex) {
                    throw new IllegalStateException(
                            "Failed to read record component '" + component.getName() + "' from " + sourceClass.getName(),
                            ex
                    );
                }
            }
            BeanUtil.fillBeanWithMap(valueMap, target, options);
            return;
        }
        BeanUtil.copyProperties(source, target, options);
    }
}
