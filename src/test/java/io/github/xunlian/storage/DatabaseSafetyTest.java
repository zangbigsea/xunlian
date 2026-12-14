package io.github.xunlian.storage;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.file.*;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.util.concurrent.*;
import org.h2.tools.Restore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * 验证退出等待未完成事务、拒绝新连接以及每日备份的恢复和保留策略。
 *
 * @author zanghaibin
 */
public class DatabaseSafetyTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));

    @Test public void shutdownWaitsForTransactionAcrossDatabaseInstances() throws Exception {
        Path path = folder.getRoot().toPath().resolve("xunlian");
        AppDatabase database = new AppDatabase(path);
        var connection = database.open();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.execute("INSERT INTO app_config VALUES('test', 'saved before exit')");
            }
            Future<?> closing = executor.submit(() -> {
                database.shutdown();
                return null;
            });
            boolean rejected = false;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!rejected && System.nanoTime() < deadline) {
                try (var ignored = new AppDatabase(path).open()) {
                    Thread.yield();
                } catch (IOException expected) {
                    assertTrue(expected.getMessage().contains("正在关闭"));
                    rejected = true;
                }
            }
            assertTrue("关闭期间必须拒绝新连接", rejected);
            assertFalse("事务尚未提交，不得完成关闭", closing.isDone());
            connection.commit();
            connection.close();
            connection.close();
            closing.get(5, TimeUnit.SECONDS);
            try (var reopened = DriverManager.getConnection("jdbc:h2:file:" + path.toAbsolutePath(), "sa", "");
                    var query = reopened.createStatement();
                    var result = query.executeQuery("SELECT content FROM app_config WHERE config_key='test'")) {
                assertTrue(result.next());
                assertEquals("saved before exit", result.getString(1));
            }
            try {
                database.open();
                fail("退出完成后不得重新打开应用连接");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("正在关闭"));
            }
        } finally {
            connection.close();
            executor.shutdownNow();
        }
    }

    @Test public void dailyBackupRestoresCommittedDataAndKeepsSevenFiles() throws Exception {
        Path path = folder.getRoot().toPath().resolve("xunlian");
        AppDatabase database = new AppDatabase(path);
        database.write("sites", "网站库内容");
        Path backups = path.getParent().resolve("backups");
        Files.createDirectories(backups);
        for (int i = 1; i <= 8; i++) {
            Files.writeString(backups.resolve("xunlian-" + LocalDate.now().minusDays(i) + ".zip"), "old");
        }
        // 在线备份必须包含已提交的数据，并允许其他连接保持打开。
        try (var held = database.open()) { database.backupDaily(); }
        Path today = backups.resolve("xunlian-" + LocalDate.now() + ".zip");
        byte[] original = Files.readAllBytes(today);
        database.write("sites", "备份之后的新内容");
        database.backupDaily();
        assertArrayEquals(original, Files.readAllBytes(today));
        try (var files = Files.list(backups)) { assertEquals(7, files.count()); }
        Path restored = folder.getRoot().toPath().resolve("restored");
        Restore.execute(today.toString(), restored.toString(), "copy");
        assertEquals("网站库内容", new AppDatabase(restored.resolve("copy")).read("sites"));
        assertEquals("备份之后的新内容", database.read("sites"));
    }

    @Test public void corruptDatabaseIsPreservedAndBackupIsNotPublished() throws Exception {
        Path path = folder.getRoot().toPath().resolve("broken");
        byte[] bytes = new byte[16384];
        new java.util.Random(1).nextBytes(bytes);
        Path file = Path.of(path + ".mv.db");
        Files.write(file, bytes);
        try {
            new AppDatabase(path).backupDaily();
            fail("损坏数据库不应被当作成功备份");
        } catch (IOException expected) {
            assertArrayEquals(bytes, Files.readAllBytes(file));
            try (var backups = Files.list(path.getParent().resolve("backups"))) {
                assertEquals(0, backups.count());
            }
        }
    }
}
