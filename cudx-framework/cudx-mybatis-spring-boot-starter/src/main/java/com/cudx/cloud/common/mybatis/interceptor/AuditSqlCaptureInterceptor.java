package com.cudx.cloud.common.mybatis.interceptor;

import cn.hutool.core.bean.BeanUtil;
import com.cudx.cloud.common.audit.AuditActionType;
import com.cudx.cloud.common.audit.AuditSanitizer;
import com.cudx.cloud.common.audit.AuditSqlCaptureContext;
import lombok.extern.slf4j.Slf4j;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.update.Update;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.mapping.ParameterMode;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.type.TypeHandlerRegistry;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.time.OffsetDateTime;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MyBatis 数据变更 SQL 自动采集拦截器（与 {@code @DataChangeAudit} AOP 切面联动）。
 * <p>
 * 工作特性：
 * <ul>
 *     <li><b>零开销守卫</b>：仅当 {@link AuditSqlCaptureContext#isActive()} 为 {@code true} 时才介入解析，未标注解的普通写操作直接透传；</li>
 *     <li><b>自动提取元数据</b>：自动从 SQL 解析业务表名（跳过 {@code audit_center.*} 防递归）、操作类型（CREATE / UPDATE / DELETE）、业务主键与影响行数；</li>
 *     <li><b>完整 SQL 脱敏</b>：按 MyBatis 参数绑定规则还原可读 SQL，并对密码、密钥、Token、手机号、邮箱等敏感字段自动脱敏；</li>
 *     <li><b>按需行快照</b>：仅当 {@code @DataChangeAudit(snapshot = true)} 时，在同一事务连接内自动抓取 {@code beforeData} / {@code afterData}（上限 50 行防全表拖垮）。</li>
 * </ul>
 */
@Slf4j
@Intercepts({
        @Signature(type = Executor.class, method = "update", args = {MappedStatement.class, Object.class})
})
public class AuditSqlCaptureInterceptor implements Interceptor {

    private static final int MAX_SNAPSHOT_ROWS = 50;
    private static final Pattern TABLE_FALLBACK_PATTERN = Pattern.compile(
            "(?i)\\b(?:INSERT\\s+INTO|UPDATE|DELETE\\s+FROM)\\s+([\\w.\"`]+)"
    );
    private static final Pattern WHERE_ID_PATTERN = Pattern.compile(
            "(?i)\\bWHERE\\b.*?\\bid\\s*=\\s*'?([0-9a-fA-F\\-]{8,64}|\\d+)'?"
    );

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        AuditSqlCaptureContext.CaptureSession session = AuditSqlCaptureContext.current();
        if (session == null || session.isSkipped()) {
            return invocation.proceed();
        }

        MappedStatement ms = (MappedStatement) invocation.getArgs()[0];
        Object parameterObject = invocation.getArgs()[1];
        SqlCommandType commandType = ms.getSqlCommandType();
        if (commandType != SqlCommandType.INSERT
                && commandType != SqlCommandType.UPDATE
                && commandType != SqlCommandType.DELETE) {
            return invocation.proceed();
        }

        BoundSql boundSql = ms.getBoundSql(parameterObject);
        String rawSql = normalizeSql(boundSql.getSql());
        ParsedSqlMeta meta = parseSqlMeta(rawSql);
        if (meta.tableName == null || meta.tableName.toLowerCase(Locale.ROOT).startsWith("audit_center.")) {
            return invocation.proceed();
        }

        List<ParamEntry> params = extractParameters(ms.getConfiguration(), boundSql, parameterObject);
        Executor executor = (Executor) invocation.getTarget();

        Map<String, Object> beforeData = null;
        if (session.isSnapshot() && (commandType == SqlCommandType.UPDATE || commandType == SqlCommandType.DELETE)) {
            beforeData = querySnapshotSafe(executor, meta, params);
        }

        Object result = invocation.proceed();
        int affectedRows = result instanceof Number n ? n.intValue() : 0;

        try {
            Map<String, Object> afterData = null;
            if (session.isSnapshot()) {
                if (commandType == SqlCommandType.INSERT) {
                    afterData = extractInsertSnapshot(parameterObject);
                } else if (commandType == SqlCommandType.UPDATE && affectedRows > 0) {
                    afterData = querySnapshotSafe(executor, meta, params);
                }
            }

            String sanitizedSql = renderSanitizedSql(rawSql, params, meta.insertColumns);
            String bizId = resolveBizId(parameterObject, sanitizedSql, beforeData, afterData);
            String action = mapAction(commandType);

            AuditSqlCaptureContext.addChange(new AuditSqlCaptureContext.CapturedSqlChange(
                    meta.tableName,
                    action,
                    bizId,
                    sanitizedSql,
                    affectedRows,
                    beforeData,
                    afterData
            ));
        } catch (Exception ex) {
            log.warn("捕获表 {} 的 SQL 审计记录失败：{}", meta.tableName, ex.getMessage());
        }

        return result;
    }

    /**
     * 解析 SQL 语法树，提取表名、WHERE 条件与 INSERT 列名列表；语法不兼容时回退正则提取表名。
     *
     * @param sql 规范化后的 SQL 字符串
     * @return 解析得到的 SQL 元数据对象
     */
    private ParsedSqlMeta parseSqlMeta(String sql) {
        try {
            Statement stmt = CCJSqlParserUtil.parse(sql);
            if (stmt instanceof Insert insert) {
                String table = cleanIdentifier(insert.getTable().getFullyQualifiedName());
                List<String> cols = insert.getColumns() != null
                        ? insert.getColumns().stream().map(c -> cleanIdentifier(c.getColumnName())).toList()
                        : List.of();
                return new ParsedSqlMeta(table, null, -1, cols);
            }
            if (stmt instanceof Update update) {
                String table = cleanIdentifier(update.getTable().getFullyQualifiedName());
                Expression where = update.getWhere();
                int whereParamOffset = computeWhereParamOffset(sql);
                return new ParsedSqlMeta(table, where != null ? where.toString() : null, whereParamOffset, List.of());
            }
            if (stmt instanceof Delete delete) {
                String table = cleanIdentifier(delete.getTable().getFullyQualifiedName());
                Expression where = delete.getWhere();
                int whereParamOffset = computeWhereParamOffset(sql);
                return new ParsedSqlMeta(table, where != null ? where.toString() : null, whereParamOffset, List.of());
            }
        } catch (Exception ex) {
            log.debug("JSqlParser 解析 SQL 失败，回退正则提取表名：{}", ex.getMessage());
        }
        Matcher matcher = TABLE_FALLBACK_PATTERN.matcher(sql);
        String fallbackTable = matcher.find() ? cleanIdentifier(matcher.group(1)) : null;
        return new ParsedSqlMeta(fallbackTable, null, -1, List.of());
    }

    /**
     * 按 MyBatis 参数映射规则提取所有 {@code ?} 占位符对应的属性名与真实值。
     *
     * @param configuration   MyBatis 全局配置对象
     * @param boundSql        已绑定的 SQL 与参数映射信息
     * @param parameterObject MyBatis 传入的参数对象
     * @return 按占位符顺序排列的参数条目列表
     */
    private List<ParamEntry> extractParameters(Configuration configuration, BoundSql boundSql, Object parameterObject) {
        List<ParameterMapping> mappings = boundSql.getParameterMappings();
        if (mappings == null || mappings.isEmpty()) {
            return List.of();
        }
        TypeHandlerRegistry typeHandlerRegistry = configuration.getTypeHandlerRegistry();
        MetaObject metaObject = parameterObject == null ? null : configuration.newMetaObject(parameterObject);
        List<ParamEntry> entries = new ArrayList<>(mappings.size());

        for (ParameterMapping pm : mappings) {
            if (pm.getMode() == ParameterMode.OUT) {
                continue;
            }
            String propertyName = pm.getProperty();
            Object value;
            if (boundSql.hasAdditionalParameter(propertyName)) {
                value = boundSql.getAdditionalParameter(propertyName);
            } else if (parameterObject == null) {
                value = null;
            } else if (typeHandlerRegistry.hasTypeHandler(parameterObject.getClass())) {
                value = parameterObject;
            } else {
                value = metaObject != null && metaObject.hasGetter(propertyName)
                        ? metaObject.getValue(propertyName)
                        : null;
            }
            entries.add(new ParamEntry(propertyName, value));
        }
        return entries;
    }

    /**
     * 将参数值脱敏后回填至 SQL 的 {@code ?} 占位符，生成完整可读的脱敏 SQL。
     *
     * @param sql           规范化后的 SQL 字符串
     * @param params        提取出的参数条目列表
     * @param insertColumns INSERT 语句的列名列表
     * @return 回填并脱敏后的完整 SQL 字符串
     */
    private String renderSanitizedSql(String sql, List<ParamEntry> params, List<String> insertColumns) {
        if (params.isEmpty()) {
            return sql;
        }
        StringBuilder sb = new StringBuilder(sql.length() + params.size() * 16);
        int paramIdx = 0;
        boolean inSingleQuote = false;

        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (ch == '\'') {
                inSingleQuote = !inSingleQuote;
                sb.append(ch);
                continue;
            }
            if (ch == '?' && !inSingleQuote && paramIdx < params.size()) {
                ParamEntry entry = params.get(paramIdx);
                String columnHint = resolveColumnHint(new ColumnHintContext(sql, i, paramIdx, entry.propertyName, insertColumns));
                Object sanitized = AuditSanitizer.sanitizeFieldValue(columnHint, entry.value);
                sb.append(formatSqlLiteral(sanitized));
                paramIdx++;
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    /**
     * 占位符列名推断上下文。
     */
    private record ColumnHintContext(
            String sql,
            int placeholderPos,
            int paramIdx,
            String propertyName,
            List<String> insertColumns
    ) {
    }

    /**
     * 推断当前 {@code ?} 占位符对应的列名或属性名，用于触发 {@link AuditSanitizer} 敏感脱敏。
     *
     * @param ctx 占位符列名推断上下文
     * @return 推断出的列名或属性名（无法推断时返回空串）
     */
    private String resolveColumnHint(ColumnHintContext ctx) {
        if (ctx.insertColumns() != null && ctx.paramIdx() < ctx.insertColumns().size()) {
            return ctx.insertColumns().get(ctx.paramIdx());
        }
        int lookbackStart = Math.max(0, ctx.placeholderPos() - 64);
        String prefix = ctx.sql().substring(lookbackStart, ctx.placeholderPos());
        String colBeforeEq = extractColumnBeforeEquals(prefix);
        if (!colBeforeEq.isEmpty()) {
            return cleanIdentifier(colBeforeEq);
        }
        if (ctx.propertyName() != null) {
            int dot = ctx.propertyName().lastIndexOf('.');
            return dot >= 0 ? ctx.propertyName().substring(dot + 1) : ctx.propertyName();
        }
        return "";
    }

    /**
     * 线性倒序扫描前缀文本末尾的 {@code <column> =} 模式，避免正则回溯。
     *
     * @param prefix 占位符前的 SQL 片段
     * @return 提取到的列名（未命中返回空串）
     */
    private String extractColumnBeforeEquals(String prefix) {
        int i = prefix.length() - 1;
        while (i >= 0 && Character.isWhitespace(prefix.charAt(i))) {
            i--;
        }
        if (i < 0 || prefix.charAt(i) != '=') {
            return "";
        }
        i--;
        while (i >= 0 && Character.isWhitespace(prefix.charAt(i))) {
            i--;
        }
        int end = i + 1;
        while (i >= 0 && isSqlIdentChar(prefix.charAt(i))) {
            i--;
        }
        return end > i + 1 ? prefix.substring(i + 1, end) : "";
    }

    /**
     * 判断字符是否属于合法的 SQL 标识符组成字符（字母、数字、下划线或引号）。
     *
     * @param c 待判断字符
     * @return 属于 SQL 标识符字符返回 {@code true}
     */
    private boolean isSqlIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '"' || c == '`';
    }

    /**
     * 在当前事务连接内按原 SQL 的 {@code WHERE} 条件查询变更前/后行快照（受 {@link #MAX_SNAPSHOT_ROWS} 上限保护）。
     * 表名经严格标识符白名单校验，WHERE 条件源自 MyBatis 已解析的静态 MappedStatement SQL 且参数全部通过预编译占位符绑定。
     *
     * @param executor MyBatis 执行器
     * @param meta     解析得到的 SQL 元数据
     * @param params   SQL 参数条目列表
     * @return 脱敏后的变更行快照 Map，未命中或查询跳过时返回 {@code null}
     */
    @SuppressWarnings("java:S2077")
    private Map<String, Object> querySnapshotSafe(Executor executor, ParsedSqlMeta meta, List<ParamEntry> params) {
        if (meta.whereClause == null || meta.whereClause.isBlank() || meta.whereParamOffset < 0
                || !isSafeTableIdentifier(meta.tableName)) {
            return null;
        }
        int wherePlaceholderCount = countPlaceholders(meta.whereClause);
        if (meta.whereParamOffset + wherePlaceholderCount > params.size()) {
            return null;
        }
        String selectSql = "SELECT * FROM " + meta.tableName + " WHERE " + meta.whereClause + " LIMIT " + MAX_SNAPSHOT_ROWS;
        try {
            Connection conn = executor.getTransaction().getConnection();
            try (PreparedStatement ps = conn.prepareStatement(selectSql)) {
                for (int i = 0; i < wherePlaceholderCount; i++) {
                    Object rawVal = params.get(meta.whereParamOffset + i).value;
                    ps.setObject(i + 1, rawVal);
                }
                try (ResultSet rs = ps.executeQuery()) {
                    List<Map<String, Object>> rows = readResultSet(rs);
                    if (rows.isEmpty()) {
                        return null;
                    }
                    if (rows.size() == 1) {
                        return rows.getFirst();
                    }
                    Map<String, Object> multi = new LinkedHashMap<>();
                    multi.put("count", rows.size());
                    multi.put("rows", rows);
                    return multi;
                }
            }
        } catch (Exception ex) {
            log.debug("跳过表 {} 的可选变更快照查询：{}", meta.tableName, ex.getMessage());
            return null;
        }
    }

    /**
     * 校验表名（含可选 schema 前缀）仅由合法 SQL 标识符字符与点号组成，防止异常拼接注入。
     *
     * @param tableName 待校验的表名
     * @return 表名合法且安全返回 {@code true}
     */
    private boolean isSafeTableIdentifier(String tableName) {
        if (tableName == null || tableName.isBlank()) {
            return false;
        }
        for (int i = 0; i < tableName.length(); i++) {
            char c = tableName.charAt(i);
            if (!isSqlIdentChar(c) && c != '.') {
                return false;
            }
        }
        return true;
    }

    /**
     * 从 {@link ResultSet} 读取脱敏后的行数据列表。
     *
     * @param rs JDBC 查询结果集
     * @return 脱敏后的行数据列表
     */
    private List<Map<String, Object>> readResultSet(ResultSet rs) throws Exception {
        ResultSetMetaData metaData = rs.getMetaData();
        int colCount = metaData.getColumnCount();
        List<Map<String, Object>> rows = new ArrayList<>();
        while (rs.next()) {
            Map<String, Object> row = new LinkedHashMap<>(colCount);
            for (int i = 1; i <= colCount; i++) {
                String colName = metaData.getColumnLabel(i);
                Object val = rs.getObject(i);
                if (val instanceof UUID u) {
                    val = u.toString();
                } else if (val instanceof TemporalAccessor) {
                    val = val.toString();
                }
                row.put(colName, val);
            }
            rows.add(AuditSanitizer.sanitizeMap(row));
        }
        return rows;
    }

    /**
     * 对 {@code INSERT} 语句将实体参数直接转换为脱敏快照 Map。
     *
     * @param parameterObject MyBatis 传入的实体参数对象
     * @return 脱敏后的字段键值快照，非实体对象或转换失败时返回 {@code null}
     */
    private Map<String, Object> extractInsertSnapshot(Object parameterObject) {
        if (parameterObject == null
                || parameterObject instanceof Map<?, ?>
                || parameterObject instanceof Collection<?>
                || parameterObject instanceof CharSequence
                || parameterObject instanceof Number
                || parameterObject instanceof UUID) {
            return null;
        }
        try {
            Map<String, Object> raw = BeanUtil.beanToMap(parameterObject, new LinkedHashMap<>(), false, false);
            return AuditSanitizer.sanitizeMap(raw);
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 自动推断业务主键 ID：优先取参数对象 {@code id}，其次取快照 {@code id}，最后从 SQL {@code WHERE id = ...} 提取。
     *
     * @param parameterObject MyBatis 参数对象
     * @param sanitizedSql    脱敏后的完整 SQL
     * @param beforeData      变更前行快照（可为空）
     * @param afterData       变更后行快照（可为空）
     * @return 推断出的业务主键 ID 字符串，未找到返回 {@code null}
     */
    private String resolveBizId(
            Object parameterObject,
            String sanitizedSql,
            Map<String, Object> beforeData,
            Map<String, Object> afterData
    ) {
        Object fromParam = extractIdFromParam(parameterObject);
        if (fromParam != null) {
            return fromParam.toString();
        }
        if (afterData != null && afterData.get("id") != null) {
            return afterData.get("id").toString();
        }
        if (beforeData != null && beforeData.get("id") != null) {
            return beforeData.get("id").toString();
        }
        Matcher matcher = WHERE_ID_PATTERN.matcher(sanitizedSql);
        if (matcher.find()) {
            return matcher.group(1);
        }
        return null;
    }

    /**
     * 从 MyBatis 参数对象（单值、Map、Wrapper 实体或 POJO）中尝试提取业务主键 {@code id}。
     *
     * @param param MyBatis 参数对象
     * @return 提取到的主键值，未找到时返回 {@code null}
     */
    private Object extractIdFromParam(Object param) {
        if (param == null) {
            return null;
        }
        if (param instanceof UUID || param instanceof Number || param instanceof String) {
            return param;
        }
        if (param instanceof Map<?, ?> map) {
            if (map.get("id") != null) {
                return map.get("id");
            }
            Object et = map.get("et");
            if (et != null) {
                return extractIdFromParam(et);
            }
            return null;
        }
        try {
            return BeanUtil.getFieldValue(param, "id");
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * 计算最外层 {@code WHERE} 关键字之前出现的 {@code ?} 占位符数量，用于定位 WHERE 参数起始偏移。
     *
     * @param sql 规范化后的 SQL 字符串
     * @return WHERE 子句首个参数偏移量；无 WHERE 子句时返回 {@code -1}
     */
    private int computeWhereParamOffset(String sql) {
        int whereIdx = lastTopLevelWhereIndex(sql);
        if (whereIdx < 0) {
            return -1;
        }
        return countPlaceholders(sql.substring(0, whereIdx));
    }

    /**
     * 扫描 SQL 寻找括号层级为 0 且不在字符串字面量内的最后一个 {@code WHERE} 关键字位置。
     *
     * @param sql SQL 字符串
     * @return 顶层 WHERE 起始下标，未找到返回 {@code -1}
     */
    private int lastTopLevelWhereIndex(String sql) {
        String upper = sql.toUpperCase(Locale.ROOT);
        int depth = 0;
        boolean inQuote = false;
        int lastIdx = -1;
        for (int i = 0; i <= upper.length() - 5; i++) {
            char ch = upper.charAt(i);
            if (ch == '\'') {
                inQuote = !inQuote;
                continue;
            }
            if (inQuote) {
                continue;
            }
            if (ch == '(') {
                depth++;
            } else if (ch == ')') {
                depth = Math.max(0, depth - 1);
            } else if (depth == 0 && upper.startsWith("WHERE", i)) {
                // 校验左右词边界，避免误命中列名中包含 WHERE 的标识符
                boolean leftOk = i == 0 || !Character.isLetterOrDigit(upper.charAt(i - 1));
                boolean rightOk = i + 5 >= upper.length() || !Character.isLetterOrDigit(upper.charAt(i + 5));
                if (leftOk && rightOk) {
                    lastIdx = i;
                }
            }
        }
        return lastIdx;
    }

    /**
     * 统计 SQL 片段中位于单引号字面量之外的 {@code ?} 参数占位符个数。
     *
     * @param fragment SQL 片段
     * @return 占位符数量
     */
    private int countPlaceholders(String fragment) {
        int count = 0;
        boolean inQuote = false;
        for (int i = 0; i < fragment.length(); i++) {
            char ch = fragment.charAt(i);
            if (ch == '\'') {
                inQuote = !inQuote;
            } else if (ch == '?' && !inQuote) {
                count++;
            }
        }
        return count;
    }

    /**
     * 将脱敏后的参数值格式化为可读的 SQL 字面量文本（超长字符串截断至 500 字符）。
     *
     * @param value 脱敏后的参数值
     * @return SQL 字面量表示
     */
    private String formatSqlLiteral(Object value) {
        if (value == null) {
            return "NULL";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value.toString();
        }
        if (value instanceof OffsetDateTime odt) {
            return "'" + odt + "'";
        }
        String text = value.toString().replace("'", "''");
        if (text.length() > 500) {
            text = text.substring(0, 500) + "...";
        }
        return "'" + text + "'";
    }

    /**
     * 将 MyBatis {@link SqlCommandType} 映射为统一审计动作名称。
     *
     * @param type SQL 命令类型
     * @return 审计动作名（CREATE / UPDATE / DELETE）
     */
    private String mapAction(SqlCommandType type) {
        return switch (type) {
            case INSERT -> AuditActionType.CREATE.name();
            case UPDATE -> AuditActionType.UPDATE.name();
            case DELETE -> AuditActionType.DELETE.name();
            default -> AuditActionType.UPDATE.name();
        };
    }

    /**
     * 折叠 SQL 中的连续空白字符并去除首尾空白。
     *
     * @param sql 原始 SQL
     * @return 单行规范化 SQL
     */
    private String normalizeSql(String sql) {
        return sql == null ? "" : sql.replaceAll("\\s+", " ").trim();
    }

    /**
     * 去除 SQL 标识符两端的双引号、反引号与空白字符。
     *
     * @param raw 原始标识符
     * @return 清理后的纯标识符名
     */
    private String cleanIdentifier(String raw) {
        return raw == null ? null : raw.replace("\"", "").replace("`", "").trim();
    }

    private record ParamEntry(String propertyName, Object value) {
    }

    private record ParsedSqlMeta(
            String tableName,
            String whereClause,
            int whereParamOffset,
            List<String> insertColumns
    ) {
    }
}
