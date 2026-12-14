package io.github.xunlian.storage;

import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.model.LinkRecord;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;
import java.util.*;

/**
 * 验证断点事务、重启状态领取、最终保存防覆盖、历史清除及损坏数据保留。
 *
 * @author zanghaibin
 */
public class ScanCheckpointStoreTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));
    private AppDatabase db;
    private ScanHistoryStore history;
    private ScanCheckpointStore checkpoints;
    @Before public void setup() {
        db = new AppDatabase(folder.getRoot().toPath().resolve("resume"));
        history = new ScanHistoryStore(db); checkpoints = new ScanCheckpointStore(db);
    }
    private ScanCheckpointStore.Batch batch(String id) {
        var b = new ScanCheckpointStore.Batch(); b.runId = id; b.currentIndex = 0;
        var p = new Crawler.Checkpoint(); p.config = new CrawlConfig().copyForSite("https://example.test/");
        p.config.timeoutMs = 23000; p.config.forceRenderPaths = "^/news/";
        p.summary = new Crawler.Summary(); p.summary.site = "example.test"; p.summary.checked = 1;
        p.summary.config = p.config; p.summary.startUrl = p.config.startUrl;
        var record = new LinkRecord("example.test", "https://example.test/", true);
        record.status = 200; record.level = LinkRecord.Level.OK;
        p.records.put(record.url, record); b.sites.add(p); return b;
    }
    @Test public void writesOnlyChangedRowsAndRejectsMissingDetails() throws Exception {
        String id = history.start("manual", "manual"); var b = batch(id);
        checkpoints.save(b); assertEquals(1, checkpoints.lastChangedRecords());
        checkpoints.save(b); assertEquals(0, checkpoints.lastChangedRecords());
        b.sites.get(0).records.values().iterator().next().error = "updated";
        checkpoints.save(b); assertEquals(1, checkpoints.lastChangedRecords());
        try (var c = db.open(); var s = c.createStatement()) { s.executeUpdate("DELETE FROM scan_checkpoint_link"); }
        assertThrows(java.io.IOException.class, () -> checkpoints.load(id));
    }
    @Test public void retainsPendingTextPagesInCheckpointMetadata() throws Exception {
        String id = history.start("text", "manual"); var batch = batch(id);
        batch.sites.get(0).textUrls.add("https://example.test/"); checkpoints.save(batch);
        assertEquals(Set.of("https://example.test/"), checkpoints.load(id).sites.get(0).textUrls);
    }

    @Test public void pausedHistoryCountsFollowSavedCheckpoint() throws Exception {
        String id = history.start("统计", "manual"); var b = batch(id); b.paused = true;
        var record = b.sites.get(0).records.values().iterator().next();
        record.contentScan = new io.github.xunlian.model.ContentScan();
        record.contentScan.inspect("13800138000", "HTTP");
        record.textScan = new io.github.xunlian.model.TextScan();
        record.textScan.add(new io.github.xunlian.model.TextScan.Finding(
                "错别字", "一般", "错词", "正词", "测试", "错词", "HTTP / p", 0, "词库"));
        assertTrue(checkpoints.save(b));
        assertEquals("已暂停", history.entry(id).state());
        assertEquals(1, history.entry(id).sensitiveCount());
        assertEquals(1, history.entry(id).textCount());
        record.contentScan = null; record.textScan = null;
        assertTrue(checkpoints.save(b));
        assertEquals(0, history.list(0, 1).get(0).sensitiveCount());
        assertEquals(0, history.entry(id).textCount());
    }

    @Test public void preservesUnstartedSiteConfigsAndDoesNotMarkThemDone() throws Exception {
        String id = history.start("batch", "manual"); var b = batch(id); b.paused = true;
        var next = new Crawler.Checkpoint(); next.config = new CrawlConfig().copyForSite("https://next.test/");
        next.config.timeoutMs = 45000; b.sites.add(next); checkpoints.save(b);
        var loaded = checkpoints.load(id);
        assertEquals(2, loaded.summaries().size());
        assertFalse(loaded.summaries().get(1).finished);
        assertTrue(loaded.summaries().get(1).paused);
        assertEquals(45000, loaded.sites.get(1).config.timeoutMs);
    }

    @Test public void restartRetainsResultsConfigAndClaimsOnce() throws Exception {
        String id = history.start("manual", "manual"); var b = batch(id);
        assertTrue(checkpoints.save(b)); history.recoverInterrupted();
        assertEquals("异常中断（可恢复）", history.list(0, 100).get(0).state());
        var recovered = checkpoints.load(id);
        assertEquals(23000, recovered.sites.get(0).config.timeoutMs);
        assertEquals("^/news/", recovered.sites.get(0).config.forceRenderPaths);
        assertEquals(1, history.load(id).records().size());
        checkpoints.claim(id);
        assertThrows(java.io.IOException.class, () -> checkpoints.claim(id));
        checkpoints.release(id);
        assertEquals("异常中断（可恢复）", history.list(0, 100).get(0).state());
    }
    @Test public void finalHistoryCommitRemovesCheckpointAndRejectsLateWrite() throws Exception {
        String id = history.start("manual", "manual"); var b = batch(id); checkpoints.save(b);
        Crawler.Summary summary = b.sites.get(0).summary; summary.finished = true;
        history.save(id, List.of(summary), b.records(), false);
        assertNull(checkpoints.load(id)); assertFalse(checkpoints.save(b));
        assertEquals("已完成", history.list(0, 100).get(0).state());
    }
    @Test public void pausedTasksBlockClearAndRecoveredClearCascades() throws Exception {
        String id = history.start("manual", "manual"); var b = batch(id); b.paused = true;
        checkpoints.save(b); assertEquals("已暂停", history.list(0,100).get(0).state());
        assertThrows(java.io.IOException.class, () -> history.clearHistory());
        history.recoverInterrupted(); assertEquals(1, history.clearHistory());
        assertNull(checkpoints.load(id));
    }
    @Test public void failedHistorySaveRetainsUsableCheckpoint() throws Exception {
        String id = history.start("manual", "manual"); var b = batch(id); checkpoints.save(b);
        assertThrows(java.io.IOException.class, () -> history.save(id, b.summaries(), Arrays.asList((LinkRecord)null), false));
        assertNotNull(checkpoints.load(id)); assertEquals(1, history.load(id).records().size());
    }
    @Test public void corruptCheckpointDoesNotGetDeletedOrClaimed() throws Exception {
        String id = history.start("manual", "manual"); checkpoints.save(batch(id));
        try (var c = db.open(); var p = c.prepareStatement("UPDATE scan_checkpoint SET payload=? WHERE run_id=?")) {
            p.setString(1, "{broken"); p.setString(2, id); p.executeUpdate();
        }
        assertThrows(java.io.IOException.class, () -> checkpoints.load(id));
        try (var c = db.open(); var s = c.createStatement(); var rows = s.executeQuery("SELECT COUNT(*) FROM scan_checkpoint")) {
            assertTrue(rows.next()); assertEquals(1, rows.getInt(1));
        }
    }
    @Test public void scheduledMetadataUsesOriginalTaskAndNoInstantReflection() throws Exception {
        String id = history.start("scheduled", "定时检测"); var b = batch(id);
        var task = new io.github.xunlian.schedule.ScheduledTask("id", "nightly", List.of("https://example.test/"),
                java.time.Instant.parse("2026-11-16T00:00:00Z"), 60, true, "", true);
        b.scheduledTask(task); checkpoints.save(b);
        assertEquals(task, checkpoints.load(id).scheduledTask());
    }
}
