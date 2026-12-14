package io.github.xunlian.storage;

import static org.junit.Assert.*;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.schedule.ScheduledTask;

import org.junit.*;
import org.junit.rules.TemporaryFolder;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/**
 * 验证旧配置迁入数据库后跨连接恢复、数据库优先、空列表持久化及邮件密文保护。
 *
 * @author zanghaibin
 */
public class DatabasePersistenceTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));

    private AppDatabase database() {
        return new AppDatabase(folder.getRoot().toPath().resolve("data/xunlian"));
    }

    @Test
    public void migratesLegacyDatabaseAndPreservesStoredData() throws Exception {
        Path directory = folder.getRoot().toPath().resolve("data");
        new AppDatabase(directory.resolve("linkchecker")).write("test", "原有配置与历史");
        AppDatabase renamed = AppDatabase.defaultDatabase(directory);
        assertEquals(directory.resolve("xunlian").toAbsolutePath(), renamed.path());
        assertEquals("原有配置与历史", renamed.read("test"));
        assertTrue(Files.exists(directory.resolve("xunlian.mv.db")));
        assertFalse(Files.exists(directory.resolve("linkchecker.mv.db")));
        assertEquals("原有配置与历史", AppDatabase.defaultDatabase(directory).read("test"));
    }

    @Test
    public void existingNewDatabaseIsNeverOverwritten() throws Exception {
        Path directory = folder.getRoot().toPath().resolve("data");
        new AppDatabase(directory.resolve("linkchecker")).write("test", "old");
        new AppDatabase(directory.resolve("xunlian")).write("test", "new");
        assertEquals("new", AppDatabase.defaultDatabase(directory).read("test"));
        assertEquals("old", new AppDatabase(directory.resolve("linkchecker")).read("test"));
    }

    @Test
    public void refusesMigrationWhileLegacyDatabaseIsLocked() throws Exception {
        Path directory = folder.getRoot().toPath().resolve("data");
        new AppDatabase(directory.resolve("linkchecker")).write("test", "old");
        try (var channel = java.nio.channels.FileChannel.open(
                directory.resolve("linkchecker.mv.db"), StandardOpenOption.WRITE);
                var lock = channel.lock()) {
            assertThrows(java.io.IOException.class,
                    () -> AppDatabase.defaultDatabase(directory).read("test"));
            assertFalse(Files.exists(directory.resolve("xunlian.mv.db")));
        }
        assertEquals("old", AppDatabase.defaultDatabase(directory).read("test"));
    }

    @Test
    public void supportsRenamedMailEnvironmentAndLegacyFallback() {
        assertEquals("new-secret", MailSettingsStore.environmentPassword(Map.of(
                "XUNLIAN_SMTP_PASSWORD", "new-secret",
                "LINKCHECKER_SMTP_PASSWORD", "old-secret")));
        assertEquals("old-secret", MailSettingsStore.environmentPassword(Map.of(
                "LINKCHECKER_SMTP_PASSWORD", "old-secret")));
        assertEquals("old-secret", MailSettingsStore.environmentPassword(Map.of(
                "XUNLIAN_SMTP_PASSWORD", "",
                "LINKCHECKER_SMTP_PASSWORD", "old-secret")));
        assertEquals("", MailSettingsStore.environmentPassword(Map.of()));
    }

    @Test
    public void importsDefaultsOnceAndPreservesLegacyFiles() throws Exception {
        Path legacy = folder.getRoot().toPath().resolve("settings.properties");
        var config = new CrawlConfig();
        config.threads = 7;
        config.excludes = "中文规则\nregex:test";
        new CrawlSettingsStore(legacy).save(config);
        String original = Files.readString(legacy);
        var store = new CrawlSettingsStore(legacy, database());
        assertEquals(7, store.load().threads);
        config.threads = 11;
        store.save(config);
        assertEquals(original, Files.readString(legacy));
        assertEquals(11, new CrawlSettingsStore(legacy, database()).load().threads);
        assertEquals(config.excludes, new CrawlSettingsStore(legacy, database()).load().excludes);
    }

    @Test
    public void migratesTasksAndDoesNotResurrectDeletedEntries() throws Exception {
        Path legacy = folder.getRoot().toPath().resolve("schedules.properties");
        var task =
                new ScheduledTask(
                        "id",
                        "巡检",
                        List.of("https://example.test/"),
                        Instant.now(),
                        0,
                        true,
                        "0 0 9 * * ?",
                        true);
        new ScheduleStore(legacy).save(List.of(task));
        var store = new ScheduleStore(legacy, database());
        assertEquals(task, store.load().get(0));
        store.save(List.of());
        assertTrue(new ScheduleStore(legacy, database()).load().isEmpty());
        assertEquals(1, new ScheduleStore(legacy).load().size());
    }

    @Test
    public void missingLegacySettingsBecomePersistentDefaults() throws Exception {
        Path missing = folder.getRoot().toPath().resolve("missing.properties");
        assertEquals(
                new CrawlConfig().threads,
                new CrawlSettingsStore(missing, database()).load().threads);
        Files.writeString(missing, "threads=9");
        assertEquals(
                new CrawlConfig().threads,
                new CrawlSettingsStore(missing, database()).load().threads);
    }

    @Test
    public void invalidLegacySettingsAreNotCommittedAndCanBeRepaired() throws Exception {
        Path legacy = folder.getRoot().toPath().resolve("bad.properties");
        Files.writeString(legacy, "threads=invalid");
        var store = new CrawlSettingsStore(legacy, database());
        try {
            store.load();
            fail("应拒绝无效设置");
        } catch (java.io.IOException expected) {
        }
        assertNull(database().read("crawl"));
        Files.writeString(legacy, "threads=8");
        assertEquals(8, store.load().threads);
    }

    @Test
    public void migratesSiteLibraryOnceAndKeepsCsvInterchange() throws Exception {
        var legacy = folder.getRoot().toPath().resolve("sites.csv").toFile();
        SiteEntry.save(legacy, List.of(new SiteEntry("https://中文.test/", "owner@example.test")));
        assertEquals("https://中文.test/", SiteEntry.loadDatabase(database(), legacy).get(0).url);
        SiteEntry.saveDatabase(database(), List.of());
        assertTrue(SiteEntry.loadDatabase(database(), legacy).isEmpty());
        assertEquals(1, SiteEntry.load(legacy).size());
    }

    @Test
    public void preservesSiteNamesInDatabaseAndCsvAndReadsLegacyEntries() throws Exception {
        var csv = folder.getRoot().toPath().resolve("named-sites.csv");
        var entry = new SiteEntry("https://site.test", "owner@example.test", "信用网站,\"测试\"");
        SiteEntry.save(csv.toFile(), List.of(entry));
        var loaded = SiteEntry.load(csv.toFile()).get(0);
        assertEquals(entry.name, loaded.name);
        assertEquals(entry.ownerEmail, loaded.ownerEmail);
        SiteEntry.saveDatabase(database(), List.of(entry));
        assertEquals(entry.name, SiteEntry.loadDatabase(database(), csv.toFile()).get(0).name);
        Files.writeString(csv, "网站地址,负责人邮箱\nhttps://old.test,old@example.test\n");
        loaded = SiteEntry.load(csv.toFile()).get(0);
        assertEquals("", loaded.name);
        assertEquals("old@example.test", loaded.ownerEmail);
        database().write("sites", "[{\"url\":\"https://old.test\",\"ownerEmail\":\"old@example.test\"}]");
        assertEquals("", SiteEntry.loadDatabase(database(), csv.toFile()).get(0).name);
        Files.writeString(csv, "网站名称,网站地址,负责人邮箱\n信用网站,https://site.test,owner@example.test\n");
        loaded = SiteEntry.load(csv.toFile()).get(0);
        assertEquals("信用网站", loaded.name);
        assertEquals(entry.url, loaded.url);
    }

    @Test
    public void migratesMailWithoutStoringPlaintextPassword() throws Exception {
        Assume.assumeTrue(com.sun.jna.Platform.isWindows());
        Path legacy = folder.getRoot().toPath().resolve("mail.properties");
        var settings =
                new MailSettingsStore.Settings(
                        "smtp.example.test",
                        465,
                        true,
                        "sender@example.test",
                        "secret-for-test",
                        "sender@example.test");
        new MailSettingsStore(legacy).save(settings);
        var store = new MailSettingsStore(legacy, database());
        assertEquals(settings, store.load());
        String content = database().read("mail");
        assertTrue(content.contains("password.encrypted"));
        assertFalse(content.contains("secret-for-test"));
        assertEquals("", store.loadWithoutPassword().password());
        store.save(settings);
        assertEquals(settings, new MailSettingsStore(legacy, database()).load());
    }
}
