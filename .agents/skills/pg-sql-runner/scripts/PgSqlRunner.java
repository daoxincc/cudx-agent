import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * 轻量级零依赖 PostgreSQL SQL 执行器（Java 21 单文件直接运行）。
 *
 * <p>用法示例：
 * <pre>
 * java -cp postgresql-42.x.jar PgSqlRunner.java --sql "SELECT now();"
 * java -cp postgresql-42.x.jar PgSqlRunner.java --file migration.sql
 * </pre>
 *
 * <p>连接参数优先读取环境变量：{@code POSTGRES_HOST}、{@code POSTGRES_PORT}、
 * {@code POSTGRES_DB}、{@code POSTGRES_USER}、{@code POSTGRES_PASSWORD}。
 */
public class PgSqlRunner {

    /**
     * 程序入口。
     *
     * @param args 命令行参数（{@code --sql <sql>} 或 {@code --file <path>}）
     * @throws Exception SQL 执行或文件读取异常
     */
    public static void main(String[] args) throws Exception {
        String sqlContent = resolveSqlInput(args);
        if (sqlContent == null || sqlContent.isBlank()) {
            System.err.println("Usage: java -cp <postgresql.jar> PgSqlRunner.java (--sql \"<SQL>\" | --file <path>)");
            System.exit(1);
        }

        String host = envOrDefault("POSTGRES_HOST", "localhost");
        String port = envOrDefault("POSTGRES_PORT", "5432");
        String db = envOrDefault("POSTGRES_DB", "cudx_agent");
        String user = envOrDefault("POSTGRES_USER", "cudx");
        String password = envOrDefault("POSTGRES_PASSWORD", "cudx123456");

        String jdbcUrl = String.format("jdbc:postgresql://%s:%s/%s?options=-c%%20TimeZone=Asia/Shanghai", host, port, db);
        try (Connection conn = DriverManager.getConnection(jdbcUrl, user, password);
             Statement stmt = conn.createStatement()) {
            boolean hasResultSet = stmt.execute(sqlContent);
            int resultIndex = 0;
            while (true) {
                if (hasResultSet) {
                    resultIndex++;
                    try (ResultSet rs = stmt.getResultSet()) {
                        printResultSet(rs, resultIndex);
                    }
                } else {
                    int updateCount = stmt.getUpdateCount();
                    if (updateCount == -1) {
                        break;
                    }
                    System.out.println("OK (affected rows: " + updateCount + ")");
                }
                hasResultSet = stmt.getMoreResults();
            }
        }
    }

    /**
     * 解析命令行传入的 SQL 文本或 SQL 文件内容。
     *
     * @param args 命令行参数
     * @return 待执行的 SQL 字符串
     * @throws Exception 文件读取失败时抛出
     */
    private static String resolveSqlInput(String[] args) throws Exception {
        if (args == null || args.length < 2) {
            return null;
        }
        if ("--sql".equals(args[0])) {
            return args[1];
        }
        if ("--file".equals(args[0])) {
            return Files.readString(Path.of(args[1]), StandardCharsets.UTF_8);
        }
        return null;
    }

    /**
     * 读取环境变量，为空时返回默认值。
     *
     * @param key      环境变量名
     * @param fallback 默认值
     * @return 生效配置值
     */
    private static String envOrDefault(String key, String fallback) {
        String val = System.getenv(key);
        return (val != null && !val.isBlank()) ? val.trim() : fallback;
    }

    /**
     * 将查询结果集以简洁的制表符表格形式打印到标准输出。
     *
     * @param rs          查询结果集
     * @param resultIndex 结果集序号
     * @throws Exception 读取结果集元数据或列值异常
     */
    private static void printResultSet(ResultSet rs, int resultIndex) throws Exception {
        ResultSetMetaData meta = rs.getMetaData();
        int colCount = meta.getColumnCount();
        List<String> headers = new ArrayList<>(colCount);
        for (int i = 1; i <= colCount; i++) {
            headers.add(meta.getColumnLabel(i));
        }
        System.out.println("-- Result #" + resultIndex + " --");
        System.out.println(String.join("\t|\t", headers));
        int rows = 0;
        while (rs.next()) {
            List<String> vals = new ArrayList<>(colCount);
            for (int i = 1; i <= colCount; i++) {
                Object v = rs.getObject(i);
                vals.add(v == null ? "NULL" : String.valueOf(v));
            }
            System.out.println(String.join("\t|\t", vals));
            rows++;
        }
        System.out.println("(" + rows + " rows)");
    }
}
