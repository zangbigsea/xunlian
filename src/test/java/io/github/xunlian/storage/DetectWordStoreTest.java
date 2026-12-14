package io.github.xunlian.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.config.TextDetectionConfig;

import java.io.StringWriter;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Properties;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * 验证独立词库表的读写、站点隔离、空词库标记、默认回填及旧数据一次性迁移。
 *
 * @author zanghaibin
 */
public class DetectWordStoreTest {

    private static final String CSV_A =
            "id,word,detect_type,error_type,suggestion,suggestion_desc,error_level\n"
                    + ",红路灯,black,error,红绿灯,红路灯书写错误,general\n";
    private static final String CSV_B =
            "id,word,detect_type,error_type,suggestion,suggestion_desc,error_level\n"
                    + ",错词甲,black,error,正词甲,甲说明,general\n";

    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));

    private AppDatabase database(String name) {
        return new AppDatabase(folder.getRoot().toPath().resolve(name));
    }

    private static List<io.github.xunlian.text.WordDictionary.Rule> parse(String csv) {
        return io.github.xunlian.text.WordDictionary.parse(csv);
    }

    @Test public void defaultProfileSavesAndReloadsRules() throws Exception {
        AppDatabase db = database("default");
        DetectWordStore words = new DetectWordStore(db);
        assertTrue(words.load(DetectWordStore.DEFAULT_PROFILE).isEmpty());
        words.saveCsv(DetectWordStore.DEFAULT_PROFILE, CSV_A);
        assertEquals(parse(CSV_A), words.load(DetectWordStore.DEFAULT_PROFILE));
        assertEquals(
                words.load(DetectWordStore.DEFAULT_PROFILE),
                new DetectWordStore(db).load(DetectWordStore.DEFAULT_PROFILE));
    }

    @Test public void siteProfilesAreIsolatedWithExplicitEmptyMarker() throws Exception {
        DetectWordStore words = new DetectWordStore(database("sites"));
        words.saveCsv(DetectWordStore.DEFAULT_PROFILE, CSV_A);
        words.saveCsv("example.test", CSV_B);
        assertEquals(parse(CSV_B), words.load("example.test"));
        // 未配置的站点读取时回退默认词库
        TextDetectionConfig fallback = new TextDetectionConfig();
        fallback.rulesCsv = "";
        words.resolve(fallback, "https://other.test/page");
        assertEquals(parse(CSV_A), parse(fallback.rulesCsv));
        // 站点显式清空词库后不回退默认词库
        words.save("example.test", List.of());
        TextDetectionConfig cleared = new TextDetectionConfig();
        cleared.rulesCsv = "";
        words.resolve(cleared, "https://example.test/page");
        assertTrue(parse(cleared.rulesCsv).isEmpty());
        // 清除站点词库后重新回退默认词库
        words.clear("example.test");
        TextDetectionConfig restored = new TextDetectionConfig();
        restored.rulesCsv = "";
        words.resolve(restored, "https://example.test/page");
        assertEquals(parse(CSV_A), parse(restored.rulesCsv));
    }

    @Test public void sameAsDefaultIgnoresHeaderAndExportDifferences() throws Exception {
        DetectWordStore words = new DetectWordStore(database("same"));
        words.saveCsv(DetectWordStore.DEFAULT_PROFILE, CSV_A);
        assertTrue(words.sameAsDefault(CSV_A));
        assertFalse(words.sameAsDefault(CSV_B));
        DetectWordStore empty = new DetectWordStore(database("empty"));
        assertTrue(empty.sameAsDefault(io.github.xunlian.text.WordDictionary.export(List.of())));
    }

    @Test public void legacyEmbeddedDictionariesMigrateOnceAndSkipDuplicates() throws Exception {
        AppDatabase db = database("legacy");
        Properties properties = new Properties();
        TextDetectionConfig legacy = new TextDetectionConfig();
        legacy.rulesCsv = CSV_A;
        properties.setProperty("threads", "4");
        properties.setProperty(
                "textDetection", new com.google.gson.Gson().toJson(legacy));
        StringWriter writer = new StringWriter();
        properties.store(writer, "Xunlian settings");
        db.write("crawl", writer.toString());
        CrawlConfig same = new CrawlConfig().copyForSite("https://same.test/");
        same.textDetection.rulesCsv = CSV_A;
        db.write("site-crawl:same", new com.google.gson.Gson().toJson(same));
        CrawlConfig differ = new CrawlConfig().copyForSite("https://differ.test/");
        differ.textDetection.rulesCsv = CSV_A + ",错词乙,black,error,正词乙,乙说明,general\n";
        db.write("site-crawl:differ", new com.google.gson.Gson().toJson(differ));

        DetectWordStore words = new DetectWordStore(db);
        words.ensureMigrated();
        assertEquals(parse(CSV_A), words.load(DetectWordStore.DEFAULT_PROFILE));
        // 与默认词库相同的站点词库不重复保存
        assertTrue(words.load("same.test").isEmpty());
        assertEquals(
                parse(CSV_A + ",错词乙,black,error,正词乙,乙说明,general\n"),
                words.load("differ.test"));
        assertEquals("1", db.read("detect-words-migrated"));
        // 迁移标记已写入，重复调用不会重新迁移
        db.write("crawl", writer.toString());
        words.ensureMigrated();
        assertEquals(parse(CSV_A), words.load(DetectWordStore.DEFAULT_PROFILE));
    }

    @Test public void settingsStoreKeepsDictionaryInTableOnly() throws Exception {
        AppDatabase db = database("settings");
        CrawlSettingsStore store =
                new CrawlSettingsStore(folder.getRoot().toPath().resolve("legacy.properties"), db);
        CrawlConfig config = new CrawlConfig();
        config.textDetection.rulesCsv = CSV_A;
        // 已完成初始化的配置不再补入内置默认规则，保存与读取的词库保持一致。
        config.textDetection.dictionarySeedVersion = 1;
        store.save(config);
        assertFalse(db.read("crawl").contains("红路灯"));
        assertEquals(parse(CSV_A), parse(store.load().textDetection.rulesCsv));
    }

    @Test public void siteSettingsReuseDefaultDictionaryWithoutDuplication() throws Exception {
        AppDatabase db = database("site-store");
        new CrawlSettingsStore(folder.getRoot().toPath().resolve("legacy.properties"), db)
                .save(new CrawlConfig());
        SiteCrawlSettingsStore sites = new SiteCrawlSettingsStore(db);
        CrawlConfig site = new CrawlConfig().copyForSite("https://example.test/");
        site.textDetection.rulesCsv = CSV_A;
        DetectWordStore words = new DetectWordStore(db);
        words.saveCsv(DetectWordStore.DEFAULT_PROFILE, CSV_A);
        sites.save("https://example.test/", site);
        // 与默认词库相同的站点不保存重复行
        assertTrue(words.load("example.test").isEmpty());
        assertEquals(parse(CSV_A), parse(sites.load("https://example.test/").textDetection.rulesCsv));
        // 站点自定义词库独立保存并按主机名读取
        site.textDetection.rulesCsv = CSV_B;
        sites.save("https://example.test/", site);
        assertEquals(parse(CSV_B), parse(sites.load("https://example.test/").textDetection.rulesCsv));
        sites.clear("https://example.test/");
        assertTrue(words.load("example.test").isEmpty());
    }

    @Test public void physicalPagingCountsFiltersAndSortsInDatabase() throws Exception {
        DetectWordStore words = new DetectWordStore(database("paging"));
        StringBuilder csv = new StringBuilder(
                "id,word,detect_type,error_type,suggestion,suggestion_desc,error_level\n");
        for (int i = 1; i <= 25; i++)
            csv.append(",词").append(String.format("%02d", i)).append(",black,error,正词,说明,general\n");
        for (int i = 1; i <= 5; i++)
            csv.append(",白").append(String.format("%02d", i)).append(",red,,,,general\n");
        words.saveCsv(DetectWordStore.DEFAULT_PROFILE, csv.toString());
        // 统计与筛选在数据库完成；关键字同时匹配原始代码和界面显示名称
        assertEquals(30, words.count(DetectWordStore.DEFAULT_PROFILE, "", ""));
        assertEquals(5, words.count(DetectWordStore.DEFAULT_PROFILE, "", "red"));
        assertEquals(6, words.count(DetectWordStore.DEFAULT_PROFILE, "词2", ""));
        assertEquals(25, words.count(DetectWordStore.DEFAULT_PROFILE, "问题词", ""));
        assertEquals(5, words.count(DetectWordStore.DEFAULT_PROFILE, "白名单", ""));
        // 物理分页：LIMIT/OFFSET 只返回当前页
        var first = words.page(DetectWordStore.DEFAULT_PROFILE, "", "", "ordinal", true, 0, 10);
        assertEquals(10, first.size());
        assertEquals("词01", first.get(0).word());
        var third = words.page(DetectWordStore.DEFAULT_PROFILE, "", "", "ordinal", true, 20, 10);
        assertEquals(10, third.size());
        assertEquals("白05", third.get(9).word());
        assertTrue(words.page(DetectWordStore.DEFAULT_PROFILE, "", "", "ordinal", true, 100, 10).isEmpty());
        // 过滤与排序同样在数据库完成
        var red = words.page(DetectWordStore.DEFAULT_PROFILE, "", "red", "word", false, 0, 10);
        assertEquals(5, red.size());
        assertEquals("白05", red.get(0).word());
        assertEquals(6, words.page(DetectWordStore.DEFAULT_PROFILE, "词2", "", "ordinal", true, 0, 10).size());
        // 排序列白名单之外的值回退为保存顺序，防止排序字段被拼接注入
        assertEquals(first, words.page(DetectWordStore.DEFAULT_PROFILE, "", "",
                "word; DROP TABLE wcm_detect_word", true, 0, 10));
        // 站点显式清空后的哨兵行不参与分页与统计
        words.save("empty.test", List.of());
        assertEquals(0, words.count("empty.test", "", ""));
        assertTrue(words.page("empty.test", "", "", "ordinal", true, 0, 10).isEmpty());
    }

    @Test public void crudPersistsImmediatelyAndDraftProfilesStayIsolated() throws Exception {
        DetectWordStore words = new DetectWordStore(database("crud"));
        words.saveCsv(DetectWordStore.DEFAULT_PROFILE, CSV_A);
        var added = new io.github.xunlian.text.WordDictionary.Rule(
                "rule01", "新词", "black", "error", "正词", "说明", "general", "");
        words.insert(DetectWordStore.DEFAULT_PROFILE, added);
        assertEquals(2, words.count(DetectWordStore.DEFAULT_PROFILE, "", ""));
        // ID 重复时由数据库主键拒绝
        assertThrows(java.io.IOException.class, () -> words.insert(DetectWordStore.DEFAULT_PROFILE, added));
        words.update(DetectWordStore.DEFAULT_PROFILE, new io.github.xunlian.text.WordDictionary.Rule(
                "rule01", "新词改", "red", "error", "正词改", "说明改", "grave", "example.test"));
        var updated = words.load(DetectWordStore.DEFAULT_PROFILE).get(1);
        assertEquals("新词改", updated.word());
        assertEquals("red", updated.detectType());
        assertEquals("example.test", updated.host());
        // 草稿范围是完整副本，编辑草稿不影响原范围
        assertFalse(words.exists("not-configured.test"));
        String draft = words.copyAsDraft(DetectWordStore.DEFAULT_PROFILE);
        assertTrue(words.exists(draft));
        assertEquals(words.load(DetectWordStore.DEFAULT_PROFILE), words.load(draft));
        words.delete(draft, List.of("rule01"));
        assertEquals(1, words.count(draft, "", ""));
        assertEquals(2, words.count(DetectWordStore.DEFAULT_PROFILE, "", ""));
        words.dropProfile(draft);
        assertFalse(words.exists(draft));
    }

    @Test public void historyOmitsDictionaryAndResolvesOnLoad() throws Exception {
        AppDatabase db = database("history");
        DetectWordStore words = new DetectWordStore(db);
        words.saveCsv(DetectWordStore.DEFAULT_PROFILE, CSV_A);
        ScanHistoryStore history = new ScanHistoryStore(db);
        io.github.xunlian.crawler.Crawler.Summary summary = new io.github.xunlian.crawler.Crawler.Summary();
        summary.site = "example.test";
        summary.startUrl = "https://example.test/";
        summary.finished = true;
        summary.config = new CrawlConfig().copyForSite("https://example.test/");
        summary.config.textDetection.rulesCsv = CSV_A;
        String id = history.start("词库", "manual");
        history.save(id, List.of(summary), List.of(), false);
        try (Connection c = db.open();
                Statement statement = c.createStatement();
                ResultSet r =
                        statement.executeQuery(
                                "SELECT summaries FROM scan_run WHERE id='" + id + "'")) {
            assertTrue(r.next());
            assertFalse(r.getString(1).contains("红路灯"));
        }
        ScanHistoryStore.Snapshot snapshot = history.load(id);
        assertEquals(
                parse(CSV_A),
                parse(snapshot.summaries().get(0).config.textDetection.rulesCsv));
    }

    @Test public void checkpointOmitsDictionaryAndResolvesOnRestore() throws Exception {
        AppDatabase db = database("checkpoint");
        DetectWordStore words = new DetectWordStore(db);
        words.saveCsv(DetectWordStore.DEFAULT_PROFILE, CSV_B);
        ScanHistoryStore history = new ScanHistoryStore(db);
        String runId = history.start("断点", "manual");
        ScanCheckpointStore checkpoints = new ScanCheckpointStore(db);
        ScanCheckpointStore.Batch batch = new ScanCheckpointStore.Batch();
        batch.runId = runId;
        batch.currentIndex = 0;
        io.github.xunlian.crawler.Crawler.Checkpoint point = new io.github.xunlian.crawler.Crawler.Checkpoint();
        point.config = new CrawlConfig().copyForSite("https://example.test/");
        point.config.textDetection.rulesCsv = CSV_B;
        point.summary = new io.github.xunlian.crawler.Crawler.Summary();
        point.summary.site = "example.test";
        point.summary.startUrl = point.config.startUrl;
        point.summary.finished = false;
        point.summary.pending = 1;
        batch.sites.add(point);
        assertTrue(checkpoints.save(batch));
        try (Connection c = db.open();
                Statement statement = c.createStatement();
                ResultSet r =
                        statement.executeQuery(
                                "SELECT payload FROM scan_checkpoint WHERE run_id='" + runId + "'")) {
            assertTrue(r.next());
            assertFalse(r.getString(1).contains("错词甲"));
        }
        assertEquals(
                parse(CSV_B),
                parse(
                        checkpoints.load(runId).sites.get(0).config.textDetection.rulesCsv));
    }
}
