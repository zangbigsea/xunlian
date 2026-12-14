package io.github.xunlian.storage;

import java.io.IOException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 校验并执行用户输入的只读 SQL 查询，读取内置 H2 数据库的表清单和结果集。
 *
 * <p>仅允许以 SELECT、WITH 或 VALUES 开头的单条查询语句，防止在查询界面修改或删除巡链的
 * 本地数据；语句校验在连接数据库之前完成。查询结果按调用方给定的行数上限截断，并限制单条
 * 语句的最长执行时间，保证程序退出时的数据库收尾不会被长时间查询阻塞。
 *
 * @author zanghaibin
 */
public final class SqlQueryRunner {

    /** 单条查询的最长执行时间（秒），超时后由数据库取消查询。 */
    static final int QUERY_TIMEOUT_SECONDS = 20;

    private SqlQueryRunner() {}

    /**
     * 单次只读查询的结果，包含列名、以文本读取的各行数据、是否达到行数上限及耗时毫秒数。
     *
     * @author zanghaibin
     */
    public record Result(
            List<String> columns, List<List<String>> rows, boolean truncated, long elapsedMillis) {}

    /**
     * 数据库中的表，包含所属模式与表名。
     *
     * @author zanghaibin
     */
    public record TableInfo(String schema, String name) {
        /** 生成查询该表时的合法表名，默认模式省略前缀。 */
        public String qualified() {
            return "PUBLIC".equals(schema) ? name : schema + "." + name;
        }
    }

    /**
     * 表的一列结构信息，包含列名、类型、是否可空及默认值。
     *
     * @author zanghaibin
     */
    public record ColumnInfo(String name, String typeName, boolean nullable, String defaultValue) {}

    /** 返回内置数据库 PUBLIC 模式下的全部用户表名，按名称排序。 */
    public static List<String> tables(AppDatabase database) throws IOException {
        Result result =
                execute(
                        database,
                        "SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES"
                                + " WHERE TABLE_SCHEMA='PUBLIC' ORDER BY TABLE_NAME",
                        10000);
        List<String> names = new ArrayList<>();
        for (List<String> row : result.rows()) names.add(row.get(0));
        return names;
    }

    /** 返回内置数据库 PUBLIC 模式的全部用户表清单，按表名排序；信息模式不在界面展示。 */
    public static List<TableInfo> allTables(AppDatabase database) throws IOException {
        Result result =
                execute(
                        database,
                        "SELECT TABLE_SCHEMA, TABLE_NAME FROM INFORMATION_SCHEMA.TABLES"
                                + " WHERE TABLE_SCHEMA='PUBLIC' ORDER BY TABLE_NAME",
                        10000);
        List<TableInfo> tables = new ArrayList<>();
        for (List<String> row : result.rows()) tables.add(new TableInfo(row.get(0), row.get(1)));
        return tables;
    }

    /** 通过 JDBC 元数据读取指定表的列结构，按定义顺序返回。 */
    public static List<ColumnInfo> columns(AppDatabase database, String schema, String table)
            throws IOException {
        if (schema == null || schema.isBlank() || table == null || table.isBlank())
            throw new IllegalArgumentException("请先在表清单中选择要查看的表");
        try (Connection connection = database.open()) {
            List<ColumnInfo> columns = new ArrayList<>();
            try (ResultSet resultSet =
                    connection.getMetaData().getColumns(null, schema, table, null)) {
                while (resultSet.next()) {
                    String defaultValue = resultSet.getString("COLUMN_DEF");
                    columns.add(
                            new ColumnInfo(
                                    resultSet.getString("COLUMN_NAME"),
                                    resultSet.getString("TYPE_NAME"),
                                    resultSet.getInt("NULLABLE") != java.sql.DatabaseMetaData.columnNoNulls,
                                    defaultValue == null ? "" : defaultValue));
                }
            }
            return columns;
        } catch (SQLException error) {
            io.github.xunlian.util.AppLog.error("SqlQueryRunner 操作异常", error);
            throw new IOException("读取表结构失败：" + error.getMessage(), error);
        }
    }

    /** 校验并执行单条只读查询，超过 maxRows 的结果被截断。 */
    public static Result execute(AppDatabase database, String sql, int maxRows) throws IOException {
        requireReadOnlyQuery(sql);
        if (maxRows <= 0) throw new IllegalArgumentException("行数上限必须大于 0");
        long started = System.nanoTime();
        try (Connection connection = database.open();
                Statement statement = connection.createStatement()) {
            statement.setMaxRows(maxRows);
            statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            try (ResultSet resultSet = statement.executeQuery(sql)) {
                ResultSetMetaData meta = resultSet.getMetaData();
                List<String> columns = new ArrayList<>();
                for (int i = 1; i <= meta.getColumnCount(); i++) columns.add(meta.getColumnLabel(i));
                List<List<String>> rows = new ArrayList<>();
                while (resultSet.next() && rows.size() < maxRows) {
                    List<String> row = new ArrayList<>(columns.size());
                    for (int i = 1; i <= columns.size(); i++) row.add(resultSet.getString(i));
                    rows.add(row);
                }
                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                return new Result(columns, List.copyOf(rows), rows.size() >= maxRows, elapsed);
            }
        } catch (SQLException error) {
            io.github.xunlian.util.AppLog.error("SqlQueryRunner 操作异常", error);
            throw new IOException("查询执行失败：" + error.getMessage(), error);
        }
    }

    /** 校验 SQL 是单条 SELECT、WITH 或 VALUES 只读查询，否则拒绝执行。 */
    static void requireReadOnlyQuery(String sql) {
        if (sql == null) throw new IllegalArgumentException("请输入要执行的 SQL 查询语句");
        int[] position = {0};
        String first = readFirstWord(sql, position);
        if (first.isEmpty()) throw new IllegalArgumentException("请输入要执行的 SQL 查询语句");
        if (!first.equals("SELECT") && !first.equals("WITH") && !first.equals("VALUES"))
            throw new IllegalArgumentException(
                    "仅支持 SELECT、WITH、VALUES 只读查询，不允许修改数据或表结构");
        if (hasContentAfterStatementEnd(sql))
            throw new IllegalArgumentException("一次只能执行一条查询语句");
    }

    /** 读取去掉空白和注释后的首个单词，返回大写形式。 */
    private static String readFirstWord(String sql, int[] position) {
        skipBlanksAndComments(sql, position);
        int index = position[0];
        int start = index;
        while (index < sql.length()
                && (Character.isLetterOrDigit(sql.charAt(index)) || sql.charAt(index) == '_')) index++;
        position[0] = index;
        return sql.substring(start, index).toUpperCase(Locale.ROOT);
    }

    /** 跳过空白、行注释和块注释。 */
    private static void skipBlanksAndComments(String sql, int[] position) {
        int index = position[0];
        while (index < sql.length()) {
            char c = sql.charAt(index);
            if (Character.isWhitespace(c)) {
                index++;
            } else if (c == '-' && index + 1 < sql.length() && sql.charAt(index + 1) == '-') {
                index += 2;
                while (index < sql.length() && sql.charAt(index) != '\n' && sql.charAt(index) != '\r')
                    index++;
            } else if (c == '/' && index + 1 < sql.length() && sql.charAt(index + 1) == '*') {
                index += 2;
                while (index + 1 < sql.length()
                        && !(sql.charAt(index) == '*' && sql.charAt(index + 1) == '/')) index++;
                index = Math.min(index + 2, sql.length());
            } else break;
        }
        position[0] = index;
    }

    /** 判断分号之后是否还有另一条语句，字符串和标识符中的分号不计入。 */
    private static boolean hasContentAfterStatementEnd(String sql) {
        int index = 0;
        boolean statementEnded = false;
        while (index < sql.length()) {
            char c = sql.charAt(index);
            if (c == '\'' || c == '"') {
                char quote = c;
                index++;
                while (index < sql.length()) {
                    if (sql.charAt(index) == quote) {
                        if (index + 1 < sql.length() && sql.charAt(index + 1) == quote) {
                            index += 2;
                            continue;
                        }
                        break;
                    }
                    index++;
                }
                index++;
            } else if (c == '-' && index + 1 < sql.length() && sql.charAt(index + 1) == '-') {
                index += 2;
                while (index < sql.length() && sql.charAt(index) != '\n') index++;
            } else if (c == '/' && index + 1 < sql.length() && sql.charAt(index + 1) == '*') {
                index += 2;
                while (index + 1 < sql.length()
                        && !(sql.charAt(index) == '*' && sql.charAt(index + 1) == '/')) index++;
                index = Math.min(index + 2, sql.length());
            } else if (c == ';') {
                statementEnded = true;
                index++;
            } else if (!Character.isWhitespace(c)) {
                if (statementEnded) return true;
                index++;
            } else index++;
        }
        return false;
    }
}
