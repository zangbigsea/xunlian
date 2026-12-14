package io.github.xunlian.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * 验证只读 SQL 查询的语句校验、结果读取、行数截断和表清单行为。
 *
 * @author zanghaibin
 */
public class SqlQueryRunnerTest {

    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));

    private AppDatabase database(String name) {
        return new AppDatabase(folder.getRoot().toPath().resolve(name));
    }

    @Test public void selectReturnsConfiguredRowsAndColumnLabels() throws Exception {
        AppDatabase database = database("select");
        database.write("sites", "网站库内容");
        SqlQueryRunner.Result result =
                SqlQueryRunner.execute(
                        database, "SELECT config_key, content FROM app_config ORDER BY config_key", 500);
        assertEquals(List.of("CONFIG_KEY", "CONTENT"), result.columns());
        assertEquals(1, result.rows().size());
        assertEquals("sites", result.rows().get(0).get(0));
        assertEquals("网站库内容", result.rows().get(0).get(1));
        assertFalse(result.truncated());
    }

    @Test public void commentsWhitespaceAndTrailingSemicolonAreAccepted() throws Exception {
        SqlQueryRunner.Result result =
                SqlQueryRunner.execute(
                        database("comments"),
                        "/* 查询常量 */\n-- 每日巡检\n  SELECT 1 AS n ; ",
                        100);
        assertEquals(List.of("N"), result.columns());
        assertEquals(List.of("1"), result.rows().get(0));
    }

    @Test public void withAndValuesQueriesAreAllowed() throws Exception {
        SqlQueryRunner.Result with =
                SqlQueryRunner.execute(
                        database("with"),
                        "WITH constant AS (SELECT 41 AS n) SELECT n + 1 AS next FROM constant",
                        10);
        assertEquals("42", with.rows().get(0).get(0));
        SqlQueryRunner.Result values =
                SqlQueryRunner.execute(database("values"), "VALUES (1, '示例')", 10);
        assertEquals("1", values.rows().get(0).get(0));
        assertEquals("示例", values.rows().get(0).get(1));
    }

    @Test public void semicolonInsideStringLiteralIsNotTreatedAsStatementEnd() throws Exception {
        SqlQueryRunner.Result result =
                SqlQueryRunner.execute(database("literal"), "SELECT ';' AS mark", 10);
        assertEquals(";", result.rows().get(0).get(0));
    }

    @Test public void maxRowsTruncatesResultSetAndFlagsResult() throws Exception {
        SqlQueryRunner.Result result =
                SqlQueryRunner.execute(database("truncate"), "SELECT x FROM SYSTEM_RANGE(1, 5)", 3);
        assertEquals(3, result.rows().size());
        assertTrue(result.truncated());
    }

    @Test public void writeAndStructureStatementsAreRejectedBeforeExecution() throws Exception {
        AppDatabase database = database("readonly");
        database.write("sites", "网站库内容");
        String[] forbidden = {
            "UPDATE app_config SET content='改动'",
            "DELETE FROM app_config",
            "INSERT INTO app_config VALUES ('k','v')",
            "DROP TABLE app_config",
            "CREATE TABLE temp(id INT)",
            "ALTER TABLE app_config DROP COLUMN content",
            "TRUNCATE TABLE app_config",
            "BACKUP TO 'nowhere.zip'",
            "SHUTDOWN",
            "CALL 1",
            "GRANT ALL ON app_config TO sa",
            "EXPLAIN SELECT 1",
            "SET READONLY TRUE"
        };
        for (String sql : forbidden) {
            try {
                SqlQueryRunner.execute(database, sql, 100);
                fail("应拒绝执行修改类语句：" + sql);
            } catch (IllegalArgumentException expected) {
                // 校验在连接数据库之前完成，语句不会执行。
            }
        }
        assertEquals("网站库内容", database.read("sites"));
    }

    @Test public void multipleStatementsAreRejected() throws Exception {
        AppDatabase database = database("multiple");
        String[] forbidden = {
            "SELECT 1 AS a; DELETE FROM app_config",
            "SELECT 1 AS a; SELECT 2 AS b",
            "SELECT 1 AS a; -- 尾随注释\nSELECT 2 AS b"
        };
        for (String sql : forbidden) {
            try {
                SqlQueryRunner.execute(database, sql, 100);
                fail("一次只允许执行一条查询：" + sql);
            } catch (IllegalArgumentException expected) {
                // 分号之后的第二条语句不会执行。
            }
        }
    }

    @Test public void emptyOrCommentOnlyStatementIsRejected() {
        String[] forbidden = {"", "   ", "-- 仅有注释", "/* 块注释 */"};
        for (String sql : forbidden) {
            try {
                SqlQueryRunner.requireReadOnlyQuery(sql);
                fail("空白或仅注释的输入不应执行：" + sql);
            } catch (IllegalArgumentException expected) {
                // 无有效语句可执行。
            }
        }
    }

    @Test public void invalidMaxRowsIsRejected() throws Exception {
        try {
            SqlQueryRunner.execute(database("limit"), "SELECT 1", 0);
            fail("行数上限必须为正数");
        } catch (IllegalArgumentException expected) {
            // 上限校验在连接数据库之前完成。
        }
    }

    @Test public void tablesListsUserTablesOfPublicSchema() throws Exception {
        List<String> tables = SqlQueryRunner.tables(database("tables"));
        assertTrue(tables.contains("APP_CONFIG"));
        assertTrue(tables.contains("SCAN_RUN"));
        assertTrue(tables.contains("WCM_DETECT_WORD"));
        assertFalse(tables.contains("TABLES"));
    }

    @Test public void allTablesListPublicSchemaOnly() throws Exception {
        List<SqlQueryRunner.TableInfo> tables = SqlQueryRunner.allTables(database("all"));
        assertTrue(tables.stream().anyMatch(
                t -> t.schema().equals("PUBLIC") && t.name().equals("APP_CONFIG")));
        assertTrue(tables.stream().noneMatch(
                t -> t.schema().equals("INFORMATION_SCHEMA")));
        // 表清单屏蔽信息模式，默认模式查询时省略前缀。
        assertEquals("APP_CONFIG", tables.stream().filter(t -> t.name().equals("APP_CONFIG"))
                .findFirst().orElseThrow().qualified());
    }

    @Test public void columnsDescribeStructureInDefinitionOrder() throws Exception {
        List<SqlQueryRunner.ColumnInfo> columns =
                SqlQueryRunner.columns(database("columns"), "PUBLIC", "APP_CONFIG");
        assertEquals("CONFIG_KEY", columns.get(0).name());
        assertFalse(columns.get(0).nullable());
        assertTrue(columns.get(0).typeName()
                .toUpperCase(java.util.Locale.ROOT).contains("CHARACTER"));
        assertEquals("CONTENT", columns.get(1).name());
        assertFalse(columns.get(1).nullable());
    }

    @Test public void columnsRejectBlankSchemaOrTable() throws Exception {
        try {
            SqlQueryRunner.columns(database("blank"), "", "APP_CONFIG");
            fail("缺少模式名时不应读取表结构");
        } catch (IllegalArgumentException expected) {
            // 表结构查询需要明确的模式和表名。
        }
    }

    @Test public void missingTableFailureBecomesIOException() {
        try {
            SqlQueryRunner.execute(database("missing"), "SELECT * FROM not_exists_table", 100);
            fail("查询不存在的表应失败");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("查询执行失败"));
        }
    }
}
