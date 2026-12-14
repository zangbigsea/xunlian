package io.github.xunlian.report;

import static org.junit.Assert.*;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.http.HttpFetcher;
import io.github.xunlian.model.LinkRecord;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.openqa.selenium.json.Json;

import java.nio.file.Files;
import java.util.*;

/**
 * 验证报告完整清单、排除原因、配置快照和诊断摘要，并检查 JSON 注入转义。
 *
 * @author zanghaibin
 */
public class ReportAuditTest {
    @Test
    public void exportsIndependentTypedFindingsAndLegacyAccessStatus() throws Exception {
        LinkRecord record = record("news", 200);
        record.level = LinkRecord.Level.WARN; // 模拟旧版因敏感内容升级的历史。
        record.contentScan = new io.github.xunlian.model.ContentScan();
        record.contentScan.inspect("13800138000 11010519491231002X", "HTTP 源码 </script>");
        Crawler.Summary summary = new Crawler.Summary();
        summary.site = record.site;
        summary.startUrl = record.url;
        summary.checked = 1;
        summary.warn = 1;
        summary.discovered = 1;
        summary.finished = true;
        var file = new java.io.File("target/detection-report-preview.html");
        ReportExporter.exportHtml(file, List.of(record), List.of(summary), List.of(record));
        String html = Files.readString(file.toPath());
        assertTrue(html.contains("错敏词"));
        int start = html.indexOf("var DATA = ") + "var DATA = ".length();
        String json = html.substring(start, html.indexOf("var PAGE_SIZE", start)).strip().replaceFirst(";$", "");
        Map<?, ?> data = new Json().toType(json, Map.class);
        Map<?, ?> saved = (Map<?, ?>) ((List<?>) data.get("records")).get(0);
        assertEquals("正常", saved.get("l"));
        assertFalse(saved.get("r").toString().contains("手机号"));
        assertEquals(2, ((List<?>) saved.get("contentFindings")).size());
        assertEquals(0, ((Number) ((Map<?, ?>) data.get("summary")).get("warn")).intValue());
        assertFalse(json.contains("13800138000"));
        assertFalse(json.contains("11010519491231002X"));
        assertFalse(json.contains("</script>"));
        var csv = folder.newFile("sensitive-only.csv");
        ReportExporter.exportSensitiveCsv(csv, record.contentScan.findings().stream()
                .map(f -> new ReportExporter.SensitiveRow(record.site, record.url, f.type(), f.evidence(), record.contentSummary())).toList());
        String exported = Files.readString(csv.toPath());
        assertTrue(exported.contains("138****8000"));
        assertFalse(exported.contains("13800138000"));
        assertFalse(exported.contains("状态码"));
    }

    @Rule
    public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));

    @Test
    public void pausedBatchKeepsUnstartedSitesAndDoesNotClaimCompletion() throws Exception {
        Crawler.Summary completed = new Crawler.Summary();
        completed.finished = true;
        completed.site = "first.test";
        completed.startUrl = "https://first.test/";
        completed.startTime = 1000;
        Crawler.Summary pending = Crawler.pendingSummary(new CrawlConfig().copyForSite("https://next.test/"), true, false);
        var file = folder.newFile("paused.html");
        ReportExporter.exportHtml(file, List.of(), List.of(completed, pending), List.of());
        String html = Files.readString(file.toPath());
        assertTrue(html.contains("已暂停（报告为断点时的中间结果）"));
        assertTrue(html.contains("未开始"));
        assertFalse(html.contains("\"state\":\"全部已完成\""));
    }

    @Test
    public void exportsFullInventoryAndConfigAsValidJson() throws Exception {
        LinkRecord normal = record("page", 200);
        LinkRecord broken = record("missing.png", 404);
        LinkRecord warning = record("protected", 430);
        warning.responseSnippet = "<script>diagnostic</script>";
        LinkRecord excluded = record("excluded", 200);
        excluded.level = LinkRecord.Level.SKIPPED;
        excluded.excludedReason = "排除规则";
        LinkRecord pending = new LinkRecord("https://example.test/pending", true);
        Crawler.Summary summary = new Crawler.Summary();
        summary.site = "example.test";
        summary.startUrl = "https://example.test/";
        summary.config = new CrawlConfig();
        summary.config.checkResources = true;
        summary.config.forceRenderPaths = "^/news/";
        summary.config.ignoredQueryParameters = "utm_source";
        normal.dynamicState = "在本次范围内完成";
        normal.contentDetectionEnabled = false;
        normal.urlAliases.add("https://example.test/page?utm_source=a");
        summary.config.excludes = "# 配置中文与 </script>\nregex:.*\\.zip$";
        summary.excluded = 1;
        summary.discovered = 5;
        summary.checked = 3;
        summary.finished = true;
        summary.renderRequested = 2;
        summary.renderFailures = Map.of(normal.url, "Chrome 启动失败 <script>");
        var file = folder.newFile("report.html");
        var inventory = List.of(normal, broken, warning, excluded, pending);
        ReportExporter.exportHtml(file, List.of(broken, warning), List.of(summary), inventory);
        String html = Files.readString(file.toPath());
        int start = html.indexOf("var DATA = ") + "var DATA = ".length();
        String json =
                html.substring(start, html.indexOf("var PAGE_SIZE", start))
                        .strip()
                        .replaceFirst(";$", "");
        Map<?, ?> data = new Json().toType(json, Map.class);
        assertEquals(Boolean.TRUE, data.get("inventoryComplete"));
        List<?> records = (List<?>) data.get("records");
        List<?> issues = (List<?>) data.get("issues");
        assertEquals(5, records.size());
        assertEquals(2, issues.size());
        assertEquals(broken.url, ((Map<?, ?>) records.get(((Number) issues.get(0)).intValue())).get("u"));
        assertEquals(warning.url, ((Map<?, ?>) records.get(((Number) issues.get(1)).intValue())).get("u"));
        Map<?, ?> site = (Map<?, ?>) ((List<?>) data.get("sites")).get(0);
        Map<?, ?> config = (Map<?, ?>) site.get("config");
        assertEquals("部分完成（动态扫描未完成）", site.get("state"));
        assertEquals(summary.renderFailures, site.get("renderFailures"));
        assertEquals("部分完成（动态扫描未完成）", ((Map<?, ?>) data.get("summary")).get("state"));
        assertEquals(Boolean.TRUE, config.get("checkResources"));
        assertEquals("^/news/", config.get("forceRenderPaths"));
        assertEquals("utm_source", config.get("ignoredQueryParameters"));
        assertTrue(json.contains("accessSummary"));
        assertTrue(json.contains("dynamicSummary"));
        assertTrue(json.contains("urlAliases"));
        assertEquals(summary.config.excludes, config.get("excludes"));
        assertFalse(json.contains("</script>"));
        assertTrue(json.contains("excludedReason"));
        var csv = folder.newFile("all-links.csv");
        ReportExporter.exportCsv(csv, inventory);
        String csvText = Files.readString(csv.toPath());
        assertTrue(csvText.contains("排除规则"));
        assertTrue(csvText.contains(normal.url));
        assertTrue(csvText.contains(pending.url));
        assertTrue(csvText.contains("Content-Type"));
    }

    private LinkRecord record(String path, int status) {
        LinkRecord record = new LinkRecord("https://example.test/" + path, true);
        HttpFetcher.Response response = new HttpFetcher.Response();
        response.status = status;
        response.finalUrl = record.url;
        record.apply(response);
        record.addSource("https://example.test/main.css");
        return record;
    }
}
