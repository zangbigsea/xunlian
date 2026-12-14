package io.github.xunlian.storage;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.model.*;
import io.github.xunlian.text.TextDetectionEngine;
import io.github.xunlian.report.ReportExporter;
import java.nio.file.Files;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * 验证校对参数、完整问题证据及复核记录持久化，并防止历史和报告丢失字段或注入脚本。
 *
 * @author zanghaibin
 */
public class TextDetectionPersistenceTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));
    private CrawlConfig config() {
        CrawlConfig cfg = new CrawlConfig().copyForSite("https://example.test/");
        cfg.textDetection.dictionaryEnabled = true; cfg.textDetection.rulesCsv += "错词,正词,错别字,提示,\n"; return cfg;
    }
    private LinkRecord record(CrawlConfig config) {
        LinkRecord r = new LinkRecord("example.test", "https://example.test/", true); r.level = LinkRecord.Level.OK; r.status = 200;
        r.textDetectionEnabled = true; r.textScan = new TextDetectionEngine(config.textDetection).inspect("<p>正文错词</p>", r.url, "HTTP", false); return r;
    }
    @Test public void settingsAndSiteCopiesRetainIndependentTextConfiguration() throws Exception {
        var store = new CrawlSettingsStore(folder.getRoot().toPath().resolve("settings.properties")); var cfg = config();
        store.save(cfg); var loaded = store.load(); assertEquals(io.github.xunlian.text.WordDictionary.parse(cfg.textDetection.rulesCsv),
                io.github.xunlian.text.WordDictionary.parse(loaded.textDetection.rulesCsv));
        assertTrue(loaded.textDetection.dictionaryEnabled);
        var copy = loaded.copyForSite("https://other.test/"); copy.textDetection.whitelist = "错词";
        assertEquals("", loaded.textDetection.whitelist);
        var sites = new SiteCrawlSettingsStore(new AppDatabase(folder.getRoot().toPath().resolve("sites")));
        sites.save(cfg.startUrl, cfg);
        // 词库全文保存到独立表，站点读取按主机名回填后规则保持一致。
        assertEquals(io.github.xunlian.text.WordDictionary.parse(cfg.textDetection.rulesCsv),
                io.github.xunlian.text.WordDictionary.parse(sites.load(cfg.startUrl).textDetection.rulesCsv));
    }
    @Test public void historyRetainsFindingFieldsAndReviewInvalidatesWhenTextChanges() throws Exception {
        var database = new AppDatabase(folder.getRoot().toPath().resolve("history")); var store = new ScanHistoryStore(database);
        var cfg = config(); var r = record(cfg); var f = r.textScan.findings().get(0);
        var reviews = new TextReviewStore(database); reviews.save(r, f, "确认问题"); r.textScan.review(f, "确认问题");
        String evidence = ManualReview.evidence(r); assertEquals("确认问题", new TextReviewStore(database).decision(r, f));
        var summary = new Crawler.Summary(); summary.site = r.site; summary.startUrl = r.url; summary.config = cfg; summary.finished = true;
        String id = store.start("校对", "manual"); store.save(id, List.of(summary), List.of(r), false);
        LinkRecord restored = store.load(id).records().get(0);
        assertEquals(f, restored.textScan.findings().get(0)); assertEquals("确认问题", restored.textScan.review(f));
        assertEquals(r.textScan.snapshots, restored.textScan.snapshots);
        restored.textScan.snapshots.add("changed");
        assertEquals("待复核", reviews.decision(restored, f)); assertNotEquals(evidence, ManualReview.evidence(restored));
    }

    @Test public void mergedLocationsSurviveHistoryAndReportExport() throws Exception {
        var database = new AppDatabase(folder.getRoot().toPath().resolve("merged"));
        var store = new ScanHistoryStore(database);
        var cfg = config(); var r = record(cfg);
        var incoming = new TextDetectionEngine(cfg.textDetection).inspect("<div class='text-tag'>正文错词</div>",
                r.url, "动态 DOM", false);
        r.textScan.merge(incoming);
        assertEquals(1, r.textScan.findings().size());
        assertEquals(2, r.textScan.locations(r.textScan.findings().get(0)).size());
        String id = store.start("merged", "manual");
        store.save(id, List.of(), List.of(r), false);
        var restored = store.load(id).records().get(0);
        assertEquals(2, restored.textScan.locations(restored.textScan.findings().get(0)).size());
        var html = folder.newFile("merged.html");
        ReportExporter.exportHtml(html, List.of(), List.of(), List.of(restored));
        String output = Files.readString(html.toPath());
        assertTrue(output.contains("\"locations\":["));
        assertTrue(output.contains("动态 DOM"));
    }
    @Test public void htmlAndCsvIncludeIndependentFindingsAndEscapeUntrustedContent() throws Exception {
        var cfg = config(); var r = record(cfg);
        r.textScan.add(new TextScan.Finding("疑似敏感内容", "疑似", "</script><script>alert(1)</script>", "建议", "依据", "上下文", "HTTP / p", 0, "模型"));
        var sum = new Crawler.Summary(); sum.site = r.site; sum.startUrl = r.url; sum.config = cfg; sum.finished = true;
        var html = folder.newFile("report.html"); ReportExporter.exportHtml(html, List.of(r), List.of(sum), List.of(r));
        String output = Files.readString(html.toPath()); assertTrue(output.contains("renderText")); assertTrue(output.contains("textFindings"));
        assertFalse(output.contains("</script><script>alert(1)</script>"));
        int start = output.indexOf("var DATA = ") + "var DATA = ".length();
        String json = output.substring(start, output.indexOf("var PAGE_SIZE", start)).strip().replaceFirst(";$", "");
        var data = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
        var saved = data.getAsJsonArray("records").get(0).getAsJsonObject();
        assertEquals(2, saved.getAsJsonArray("textFindings").size()); assertEquals("错词", saved.getAsJsonArray("textFindings").get(0).getAsJsonObject().get("original").getAsString());
        assertEquals("正常", saved.get("l").getAsString());
        var csv = folder.newFile("report.csv"); ReportExporter.exportCsv(csv, List.of(r));
        assertTrue(Files.readString(csv.toPath()).contains("错敏词检测覆盖")); assertTrue(Files.readString(csv.toPath()).contains("错词"));
    }
    @Test public void directKeyIsEncryptedRestoredAndOmittedFromReports() throws Exception {
        org.junit.Assume.assumeTrue(com.sun.jna.Platform.isWindows());
        var cfg = config(); cfg.textDetection.setApiKey("test-persisted-api-key");
        var store = new CrawlSettingsStore(folder.getRoot().toPath().resolve("key-settings.properties")); store.save(cfg);
        String saved = Files.readString(folder.getRoot().toPath().resolve("key-settings.properties"));
        assertFalse(saved.contains("test-persisted-api-key"));
        assertEquals("test-persisted-api-key", store.load().textDetection.apiKey());
        assertEquals("test-persisted-api-key", cfg.copyForSite(cfg.startUrl).textDetection.apiKey());
        var sum = new Crawler.Summary(); sum.site = "example.test"; sum.startUrl = cfg.startUrl; sum.config = cfg; sum.finished = true;
        var html = folder.newFile("key-report.html"); ReportExporter.exportHtml(html, List.of(), List.of(sum), List.of());
        String output = Files.readString(html.toPath()); assertFalse(output.contains("test-persisted-api-key"));
        assertFalse(output.contains(cfg.textDetection.encryptedApiKey));
        cfg.textDetection.encryptedApiKey = "damaged";
        cfg.textDetection.setApiKey("replacement-key"); assertEquals("replacement-key", cfg.textDetection.apiKey());
    }
}
