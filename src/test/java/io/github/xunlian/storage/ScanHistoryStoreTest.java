package io.github.xunlian.storage;

import static org.junit.Assert.*;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.report.ReportExporter;

import org.junit.*;
import org.junit.rules.TemporaryFolder;

import java.nio.file.*;
import java.util.*;

/**
 * 验证历史的完整证据及配置恢复、跨执行隔离、分页、中断状态与失败事务回滚。
 *
 * @author zanghaibin
 */
public class ScanHistoryStoreTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));

    @Test public void findingTotalsPersistBackfillAndUpdateOnResave() throws Exception {
        var database = new AppDatabase(folder.getRoot().toPath().resolve("counts/history"));
        var store = new ScanHistoryStore(database);
        String id = store.start("统计", "手动检测");
        var record = new LinkRecord("example.test", "https://example.test/", true);
        record.contentScan = new io.github.xunlian.model.ContentScan();
        record.contentScan.inspect("13800138000 13900139000 13800138000", "HTTP");
        record.textScan = new io.github.xunlian.model.TextScan();
        record.textScan.add(new io.github.xunlian.model.TextScan.Finding(
                "错别字", "一般", "错词", "正词", "测试", "错词", "HTTP / p", 0, "词库"));
        store.save(id, List.of(summary()), List.of(record), false);
        assertEquals(2, store.entry(id).sensitiveCount());
        assertEquals(1, store.entry(id).textCount());
        assertEquals(store.entry(id), store.list(0, 1).get(0));
        try (var c = database.open(); var p = c.prepareStatement(
                "UPDATE scan_run SET sensitive_count=NULL,text_count=NULL WHERE id=?")) {
            p.setString(1, id); p.executeUpdate();
        }
        assertEquals(2, store.list(0, 1).get(0).sensitiveCount());
        assertEquals(1, store.entry(id).textCount());
        try (var c = database.open(); var p = c.prepareStatement("SELECT sensitive_count,text_count FROM scan_run WHERE id=?")) {
            p.setString(1, id);
            try (var r = p.executeQuery()) { assertTrue(r.next()); assertEquals(2, r.getInt(1)); assertEquals(1, r.getInt(2)); }
        }
        store.save(id, List.of(summary()), List.of(), false);
        assertEquals(0, store.entry(id).sensitiveCount());
        assertEquals(0, store.entry(id).textCount());
    }

    @Test
    public void comparisonMetadataUsesLatestStateAndRejectsDeletedRun() throws Exception {
        ScanHistoryStore store=store(); String id=store.start("compare", "manual");
        assertEquals("检测中",store.entry(id).state());
        store.save(id,List.of(summary()),List.of(),false);
        assertNotEquals("检测中",store.entry(id).state());
        assertEquals(store.list(0,1).get(0),store.entry(id));
        store.clearHistory(); assertThrows(java.io.IOException.class,()->store.entry(id));
    }

    @Test
    public void oldLinkJsonInitializesNewCoverageFields() {
        LinkRecord old = new com.google.gson.Gson().fromJson(
                "{\"site\":\"example.test\",\"url\":\"https://example.test/\",\"internal\":true,\"level\":\"OK\",\"status\":200}", LinkRecord.class);
        assertNotNull(old.urlAliases);
        assertTrue(old.urlAliases.isEmpty());
        assertTrue(old.dynamicSummary().contains("未记录"));
        assertTrue(old.contentSummary().contains("未记录"));
        assertTrue(old.accessSummary().contains("访问成功"));
    }

    @Test
    public void timingSnapshotSurvivesHistoryAndOldRecordsRemainUnknown() throws Exception {
        Crawler.Summary old = summary();
        String first = store().start("old", "manual");
        store().save(first, List.of(old), List.of(), false);
        assertFalse(store().load(first).summaries().get(0).timingAvailable);
        Crawler.Summary current = summary();
        current.timingAvailable = true; current.httpMs = 123; current.interactionMs = 456;
        current.slowPages = Map.of("https://example.test/", 789L);
        String second = store().start("new", "manual");
        store().save(second, List.of(current), List.of(), false);
        Crawler.Summary loaded = store().load(second).summaries().get(0);
        assertTrue(loaded.timingAvailable);
        assertEquals(123, loaded.httpMs);
        assertEquals(456, loaded.interactionMs);
        assertEquals(Long.valueOf(789), loaded.slowPages.get("https://example.test/"));
    }

    @Test
    public void deleteRemovesOnlyTargetRunAndRelatedRecords() throws Exception {
        AppDatabase database = new AppDatabase(folder.getRoot().toPath().resolve("delete-single"));
        ScanHistoryStore history = new ScanHistoryStore(database);
        ManualReviewStore reviews = new ManualReviewStore(database);
        String first = history.start("第一条", "手动检测");
        history.save(first, List.of(summary()), List.of(record()), false);
        String second = history.start("第二条", "手动检测");
        history.save(second, List.of(summary()), List.of(record()), false);
        LinkRecord targetRecord = record();
        reviews.save(targetRecord, first, "已忽略", "本次忽略", 0L, false);
        reviews.save(targetRecord, second, "已确认问题", "另一条保留", 0L, false);
        reviews.save(targetRecord, "", "已标记误报", "长期规则保留", 0L, false);
        try (var c = database.open(); var p = c.prepareStatement(
                "INSERT INTO scan_checkpoint(run_id,updated,payload) VALUES(?,1,'{}')")) {
            p.setString(1, first);
            p.executeUpdate();
        }
        history.delete(first);
        reviews.forgetRunRules(first);
        assertThrows(java.io.IOException.class, () -> history.entry(first));
        assertEquals(1, history.list(0, 10).size());
        assertEquals(second, history.list(0, 10).get(0).id());
        assertEquals(1, history.load(second).records().size());
        try (var c = database.open(); var st = c.createStatement()) {
            try (var r = st.executeQuery("SELECT COUNT(*) FROM scan_link WHERE run_id='" + first + "'")) {
                r.next(); assertEquals(0, r.getInt(1));
            }
            try (var r = st.executeQuery("SELECT COUNT(*) FROM scan_checkpoint WHERE run_id='" + first + "'")) {
                r.next(); assertEquals(0, r.getInt(1));
            }
            try (var r = st.executeQuery("SELECT COUNT(*) FROM manual_review WHERE run_id='" + first + "'")) {
                r.next(); assertEquals(0, r.getInt(1));
            }
            try (var r = st.executeQuery("SELECT COUNT(*) FROM manual_review_event WHERE run_id='" + first + "'")) {
                r.next(); assertEquals(0, r.getInt(1));
            }
            try (var r = st.executeQuery("SELECT COUNT(*) FROM manual_review WHERE run_id IN ('','" + second + "')")) {
                r.next(); assertEquals(2, r.getInt(1));
            }
        }
        assertEquals(2, reviews.list().size());
    }

    @Test
    public void deleteRefusesActivePausedMissingAndRollsBackOnFailure() throws Exception {
        AppDatabase database = new AppDatabase(folder.getRoot().toPath().resolve("delete-guards"));
        ScanHistoryStore history = new ScanHistoryStore(database);
        String running = history.start("进行中", "手动检测");
        assertThrows(java.io.IOException.class, () -> history.delete(running));
        String paused = history.start("已暂停", "手动检测");
        try (var c = database.open(); var p = c.prepareStatement("UPDATE scan_run SET state='已暂停' WHERE id=?")) {
            p.setString(1, paused); p.executeUpdate();
        }
        assertThrows(java.io.IOException.class, () -> history.delete(paused));
        assertThrows(java.io.IOException.class, () -> history.delete("missing-id"));

        String blocked = history.start("受阻", "手动检测");
        history.save(blocked, List.of(summary()), List.of(record()), false);
        try (var c = database.open(); var st = c.createStatement()) {
            st.execute("CREATE TABLE single_delete_blocker (run_id VARCHAR(36) REFERENCES scan_run(id))");
            st.executeUpdate("INSERT INTO single_delete_blocker VALUES('" + blocked + "')");
        }
        assertThrows(java.io.IOException.class, () -> history.delete(blocked));
        assertEquals(1, history.load(blocked).records().size());
    }

    @Test
    public void clearRemovesHistoryAndLinksButPreservesConfiguration() throws Exception {
        AppDatabase database = new AppDatabase(folder.getRoot().toPath().resolve("clear"));
        ScanHistoryStore history = new ScanHistoryStore(database);
        String id = history.start("test", "manual");
        history.save(id, List.of(), List.of(), false);
        try (var c = database.open(); var st = c.createStatement()) {
            st.executeUpdate("INSERT INTO app_config VALUES('settings','keep')");
            st.executeUpdate("INSERT INTO scan_link VALUES('" + id + "',0,'{}')");
        }
        assertEquals(1, history.clearHistory());
        assertTrue(history.list(0, 100).isEmpty());
        try (var c = database.open(); var st = c.createStatement()) {
            try (var rows = st.executeQuery("SELECT COUNT(*) FROM scan_link")) {
                rows.next(); assertEquals(0, rows.getInt(1));
            }
            try (var rows = st.executeQuery("SELECT content FROM app_config")) {
                assertTrue(rows.next()); assertEquals("keep", rows.getString(1));
            }
        }
        String next = history.start("new", "manual");
        history.save(next, List.of(), List.of(), false);
        assertEquals(1, history.list(0, 100).size());
    }

    @Test
    public void clearRefusesActiveScan() throws Exception {
        ScanHistoryStore history = store();
        history.start("active", "manual");
        assertThrows(java.io.IOException.class, history::clearHistory);
        assertEquals(1, history.list(0, 100).size());
    }

    @Test
    public void failedClearRollsBackDeletedLinks() throws Exception {
        AppDatabase database = new AppDatabase(folder.getRoot().toPath().resolve("rollback"));
        ScanHistoryStore history = new ScanHistoryStore(database);
        String id = history.start("test", "manual");
        history.save(id, List.of(), List.of(), false);
        try (var c = database.open(); var st = c.createStatement()) {
            st.executeUpdate("INSERT INTO scan_link VALUES('" + id + "',0,'{}')");
            st.execute("CREATE TABLE deletion_blocker (run_id VARCHAR(36) REFERENCES scan_run(id))");
            st.executeUpdate("INSERT INTO deletion_blocker VALUES('" + id + "')");
        }
        assertThrows(java.io.IOException.class, history::clearHistory);
        assertEquals(1, history.list(0, 100).size());
        assertEquals(1, history.load(id).records().size());
    }

    private ScanHistoryStore store() {
        return new ScanHistoryStore(
                new AppDatabase(folder.getRoot().toPath().resolve("data/history")));
    }

    private Crawler.Summary summary() {
        var s = new Crawler.Summary();
        s.site = "中文.test";
        s.startUrl = "https://example.test/";
        s.checked = 1;
        s.broken = 1;
        s.finished = true;
        s.config = new CrawlConfig();
        s.config.excludes = "中文排除规则";
        s.renderFailures = Map.of("https://example.test/dynamic", "浏览器超时");
        return s;
    }

    private LinkRecord record() {
        var r = new LinkRecord("中文.test", "https://example.test/失效?a=1&b=2", false);
        r.level = LinkRecord.Level.BROKEN;
        r.status = 404;
        r.error = "页面不存在";
        r.depth = 3;
        r.addSource("https://example.test/source");
        r.addSource("https://example.test/source");
        r.browserNetwork = true;
        r.requestMethod = "POST";
        r.requestType = "Fetch";
        r.browserStatus = 200;
        r.browserResult = "浏览器可访问";
        r.responseSnippet = "<html>错误正文</html>";
        r.httpFailure = "HTTP 原始请求异常";
        r.browserResponseSnippet = "浏览器摘要";
        r.excludedReason = "排除原因";
        r.accessRestriction = "访问证据";
        return r;
    }

    @Test
    public void restoresFullEvidenceAndExportsAfterReopening() throws Exception {
        String id = store().start("手动检测", "手动检测");
        store().save(id, List.of(summary()), List.of(record()), false);
        var snapshot = store().load(id);
        var actual = snapshot.records().get(0);
        var expected = record();
        assertTrue(actual.browserNetwork);
        assertEquals("POST", actual.requestMethod);
        assertEquals("Fetch", actual.requestType);
        assertEquals(expected.site, actual.site);
        assertEquals(expected.url, actual.url);
        assertFalse(actual.internal);
        assertEquals(404, actual.status);
        assertEquals(LinkRecord.Level.BROKEN, actual.level);
        assertEquals(expected.sources, actual.sources);
        assertEquals(2, actual.refCount.get());
        assertEquals(3, actual.depth);
        assertEquals(expected.responseSnippet, actual.responseSnippet);
        assertEquals(expected.httpFailure, actual.httpFailure);
        assertEquals(200, actual.browserStatus);
        assertEquals(expected.browserResponseSnippet, actual.browserResponseSnippet);
        assertEquals(expected.excludedReason, actual.excludedReason);
        assertEquals(expected.accessRestriction, actual.accessRestriction);
        assertEquals("中文排除规则", snapshot.summaries().get(0).config.excludes);
        assertEquals(summary().renderFailures, snapshot.summaries().get(0).renderFailures);
        assertEquals("部分完成", store().list(0, 100).get(0).state());
        Path report = folder.getRoot().toPath().resolve("report.html");
        ReportExporter.exportHtml(
                report.toFile(), snapshot.records(), snapshot.summaries(), snapshot.records());
        String html = Files.readString(report);
        assertTrue(html.contains("example.test/source"));
        assertTrue(html.contains("\"requestMethod\":\"POST\""));
        Path csv = folder.getRoot().toPath().resolve("links.csv");
        ReportExporter.exportCsv(csv.toFile(), snapshot.records());
        assertTrue(Files.readString(csv).contains("\"POST\",\"Fetch\",true"));
    }

    @Test
    public void newRunKeepsPreviousResultsAndPaginationHasNoOverlap() throws Exception {
        String first = store().start("第一轮", "手动检测");
        store().save(first, List.of(summary()), List.of(record()), true);
        String second = store().start("第二轮", "定时检测");
        store().save(second, List.of(), List.of(), false);
        assertEquals(1, store().load(first).records().size());
        assertTrue(store().load(second).records().isEmpty());
        assertNotEquals(store().list(0, 1).get(0).id(), store().list(1, 1).get(0).id());
        assertTrue(store().list(2, 1).isEmpty());
        assertEquals(
                "已停止",
                store().list(0, 10).stream()
                        .filter(e -> e.id().equals(first))
                        .findFirst()
                        .get()
                        .state());
    }

    @Test
    public void failedReplacementRollsBackMetadataAndLinks() throws Exception {
        String id = store().start("事务测试", "手动检测");
        store().save(id, List.of(summary()), List.of(record()), false);
        List<LinkRecord> invalid = new ArrayList<>();
        invalid.add(record());
        invalid.add(null);
        // 在已更新统计及删除旧链接后触发异常，整个事务必须回滚。
        try {
            store().save(id, List.of(), invalid, true);
            fail("应拒绝不存在的执行");
        } catch (java.io.IOException expected) {
        }
        assertEquals(1, store().load(id).records().size());
        assertEquals("部分完成", store().list(0, 10).get(0).state());
    }

    @Test
    public void interruptedRunIsNotReportedAsCompleted() throws Exception {
        String id = store().start("中断测试", "手动检测");
        store().recoverInterrupted();
        assertTrue(store().list(0, 10).get(0).state().contains("异常中断"));
        assertTrue(store().load(id).records().isEmpty());
    }
}
