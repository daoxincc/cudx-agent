package com.cudx.cloud.export.core;

import com.cudx.cloud.export.annotation.ExportColumn;
import com.cudx.cloud.export.model.ExportColumnDef;
import lombok.extern.slf4j.Slf4j;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;

/**
 * 基于 {@link ExportColumn} 注解的列定义反射解析器。
 * <p>原生支持 Java 21 {@code record} 组件、普通 POJO 字段（含父类继承字段）及无参 getter 方法，并按类型缓存解析结果。</p>
 */
@Slf4j
public final class ExportColumnResolver {

    private static final ConcurrentMap<Class<?>, List<ExportColumnDef<?>>> CACHE = new ConcurrentHashMap<>();

    private ExportColumnResolver() {
    }

    /**
     * 解析指定模型类型上的 {@link ExportColumn} 列定义列表（按 {@code order} 升序）。
     *
     * @param modelClass 导出模型类（支持 Java {@code record} 或普通 POJO）
     * @param <T>        模型类型
     * @return 不可变列定义列表
     */
    @SuppressWarnings("unchecked")
    public static <T> List<ExportColumnDef<T>> resolve(Class<T> modelClass) {
        Objects.requireNonNull(modelClass, "modelClass must not be null");
        List<ExportColumnDef<?>> cached = CACHE.computeIfAbsent(modelClass, ExportColumnResolver::inspectClass);
        List<ExportColumnDef<T>> result = new ArrayList<>(cached.size());
        for (ExportColumnDef<?> def : cached) {
            result.add((ExportColumnDef<T>) def);
        }
        return List.copyOf(result);
    }

    private static List<ExportColumnDef<?>> inspectClass(Class<?> modelClass) {
        List<OrderedColumn> columns = new ArrayList<>();
        Set<String> seenNames = new LinkedHashSet<>();

        if (modelClass.isRecord()) {
            inspectRecordComponents(modelClass, columns, seenNames);
        } else {
            inspectFields(modelClass, columns, seenNames);
        }
        inspectAnnotatedMethods(modelClass, columns, seenNames);

        if (columns.isEmpty()) {
            throw new IllegalArgumentException(
                    "No @ExportColumn annotations found on export model: " + modelClass.getName()
            );
        }

        columns.sort(Comparator.comparingInt(OrderedColumn::order).thenComparingInt(OrderedColumn::sequence));
        List<ExportColumnDef<?>> defs = new ArrayList<>(columns.size());
        for (OrderedColumn ordered : columns) {
            defs.add(ordered.definition());
        }
        return List.copyOf(defs);
    }

    private static void inspectRecordComponents(
            Class<?> modelClass,
            List<OrderedColumn> columns,
            Set<String> seenNames
    ) {
        RecordComponent[] components = modelClass.getRecordComponents();
        for (RecordComponent component : components) {
            ExportColumn annotation = component.getAnnotation(ExportColumn.class);
            if (annotation == null) {
                annotation = component.getAccessor().getAnnotation(ExportColumn.class);
            }
            if (annotation == null) {
                continue;
            }
            Method accessor = component.getAccessor();
            accessor.setAccessible(true);
            seenNames.add(accessor.getName());
            Function<Object, Object> extractor = target -> invokeMethod(accessor, target);
            columns.add(new OrderedColumn(annotation.order(), columns.size(), toColumnDef(annotation, extractor)));
        }
    }

    private static void inspectFields(
            Class<?> modelClass,
            List<OrderedColumn> columns,
            Set<String> seenNames
    ) {
        List<Class<?>> hierarchy = new ArrayList<>();
        for (Class<?> cursor = modelClass; cursor != null && cursor != Object.class; cursor = cursor.getSuperclass()) {
            hierarchy.add(cursor);
        }
        for (int i = hierarchy.size() - 1; i >= 0; i--) {
            for (Field field : hierarchy.get(i).getDeclaredFields()) {
                ExportColumn annotation = field.getAnnotation(ExportColumn.class);
                if (annotation == null || !seenNames.add(field.getName())) {
                    continue;
                }
                field.setAccessible(true);
                Function<Object, Object> extractor = target -> readField(field, target);
                columns.add(new OrderedColumn(annotation.order(), columns.size(), toColumnDef(annotation, extractor)));
            }
        }
    }

    private static void inspectAnnotatedMethods(
            Class<?> modelClass,
            List<OrderedColumn> columns,
            Set<String> seenNames
    ) {
        for (Method method : modelClass.getMethods()) {
            if (method.getDeclaringClass() == Object.class || method.getParameterCount() > 0) {
                continue;
            }
            ExportColumn annotation = method.getAnnotation(ExportColumn.class);
            if (annotation == null || !seenNames.add(method.getName())) {
                continue;
            }
            method.setAccessible(true);
            Function<Object, Object> extractor = target -> invokeMethod(method, target);
            columns.add(new OrderedColumn(annotation.order(), columns.size(), toColumnDef(annotation, extractor)));
        }
    }

    private static ExportColumnDef<Object> toColumnDef(
            ExportColumn annotation,
            Function<Object, Object> extractor
    ) {
        return new ExportColumnDef<>(
                annotation.title(),
                annotation.width(),
                extractor,
                annotation.datePattern(),
                annotation.trueText(),
                annotation.falseText(),
                annotation.defaultValue()
        );
    }

    private static Object invokeMethod(Method method, Object target) {
        if (target == null) {
            return null;
        }
        try {
            return method.invoke(target);
        } catch (ReflectiveOperationException ex) {
            log.warn("Failed to invoke export accessor method {}: {}", method.getName(), ex.getMessage(), ex);
            throw new IllegalStateException("读取导出字段失败: " + method.getName(), ex);
        }
    }

    private static Object readField(Field field, Object target) {
        if (target == null) {
            return null;
        }
        try {
            return field.get(target);
        } catch (IllegalAccessException ex) {
            log.warn("Failed to read export field {}: {}", field.getName(), ex.getMessage(), ex);
            throw new IllegalStateException("读取导出字段失败: " + field.getName(), ex);
        }
    }

    private record OrderedColumn(int order, int sequence, ExportColumnDef<?> definition) {
    }
}
