package io.github.xunlian.storage;

import io.github.xunlian.model.*;
import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.report.ReportExporter;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.util.*;
import java.nio.file.Files;
import static org.junit.Assert.*;

/**
 * 验证人工判断的跨任务范围、失效条件、撤销流水及报告中的自动证据保留。
 *
 * @author zanghaibin
 */
public class ManualReviewStoreTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));
    private AppDatabase db() throws Exception { return new AppDatabase(folder.getRoot().toPath().resolve("reviews")); }
    private LinkRecord record() {
        LinkRecord r = new LinkRecord("example.test", "https://example.test/a", true);
        r.status = 430; r.level = LinkRecord.Level.WARN; r.error = "等待人工确认";
        return r;
    }
    @Test public void exactScopeSurvivesRestartAndDoesNotChangeAutomaticResult() throws Exception {
        ManualReviewStore store = new ManualReviewStore(db()); LinkRecord r = record();
        store.save(r, "", "已标记误报", "浏览器可打开", 0, false);
        ManualReviewStore restarted = new ManualReviewStore(db()); restarted.refresh();
        LinkRecord next = record(); restarted.apply(next, "next");
        assertEquals("已标记误报", next.manualSummary()); assertEquals(430, next.status);
        assertEquals(LinkRecord.Level.WARN, next.level);
        LinkRecord external = new LinkRecord("other.test", r.url, true);
        restarted.apply(external, "next"); assertNull(external.manualReview);
        next.requestMethod = "POST"; restarted.apply(next, "next"); assertNull(next.manualReview);
        next = record(); next.browserNetwork = true; restarted.apply(next, "next"); assertNull(next.manualReview);
        next = new LinkRecord(r.site, r.url + "?page=2", true); restarted.apply(next, "next"); assertNull(next.manualReview);
    }
    @Test public void taskScopeExpiryEvidenceChangeAndRevokeRequireConfirmation() throws Exception {
        ManualReviewStore store = new ManualReviewStore(db()); LinkRecord r = record();
        store.save(r, "run-a", "已忽略", "暂缓整改", 0, false);
        LinkRecord other = record(); store.apply(other, "run-b"); assertNull(other.manualReview);
        store.apply(other, "run-a"); assertEquals("已忽略", other.manualSummary());
        other.status = 404; assertEquals("证据变化，需重新确认", other.manualSummary());
        other.status = 430; other.refCount.set(99); other.elapsedMs = 900;
        assertEquals("已忽略", other.manualSummary());
        other.manualReview.expiresAt = 1; assertEquals("已过期，待确认", other.manualSummary());
        store.save(other, "run-a", "已忽略", "撤销处理", 0, true);
        assertEquals("已撤销，待确认", other.manualSummary());
        try (var c = db().open(); var s = c.createStatement(); var rs = s.executeQuery("SELECT COUNT(*) FROM manual_review_event")) {
            rs.next(); assertEquals(2, rs.getInt(1));
        }
    }
    @Test public void scopedRevocationOverridesBroadRule() throws Exception {
        ManualReviewStore store = new ManualReviewStore(db()); LinkRecord r = record();
        store.save(r, "", "已标记误报", "长期规则", 0, false);
        store.save(r, "run-a", "已忽略", "本次撤销", 0, true);
        store.apply(r, "run-a"); assertTrue(r.manualSummary().startsWith("已撤销"));
        store.apply(r, "run-b"); assertEquals("已标记误报", r.manualSummary());
    }
    @Test public void sensitiveEvidenceChangesInvalidateEvenWhenMaskedValuesMatch() throws Exception {
        ManualReviewStore store = new ManualReviewStore(db()); LinkRecord r = record();
        r.contentScan = new ContentScan(); r.contentScan.inspect("13812345678", "正文");
        store.save(r, "", "已确认问题", "待整改 13812345678", 0, false);
        assertFalse(r.manualDetails().contains("13812345678"));
        r.contentScan = new ContentScan(); r.contentScan.inspect("13899995678", "正文");
        assertTrue(r.manualSummary().contains("证据变化"));
    }
    @Test public void historyUsesCurrentRulesAndExportsSeparateEvidence() throws Exception {
        AppDatabase db = db(); ScanHistoryStore history = new ScanHistoryStore(db);
        ManualReviewStore reviews = new ManualReviewStore(db); LinkRecord r = record();
        String id = history.start("test", "manual"); Crawler.Summary summary = new Crawler.Summary();
        summary.finished = true; summary.site = r.site; summary.startUrl = r.url;
        history.save(id, List.of(summary), List.of(r), false);
        reviews.save(r, id, "已标记误报", "<script>alert(1)</script>", 0, false);
        LinkRecord loaded = history.load(id).records().get(0);
        assertEquals("已标记误报", loaded.manualSummary()); assertEquals(LinkRecord.Level.WARN, loaded.level);
        var csv = folder.newFile("review.csv"); ReportExporter.exportCsv(csv, List.of(loaded));
        String csvText = Files.readString(csv.toPath()); assertTrue(csvText.contains("人工处理状态"));
        assertTrue(csvText.contains("已标记误报")); assertTrue(csvText.contains("430"));
        var html = folder.newFile("review.html"); ReportExporter.exportHtml(html, List.of(loaded), List.of(summary), List.of(loaded));
        assertFalse(Files.readString(html.toPath()).contains("<script>alert(1)</script>"));
        reviews.save(r, "", "已忽略", "保留长期设置", 0, false);
        history.clearHistory(); reviews.refresh(); reviews.apply(r, id);
        assertEquals("已忽略", r.manualSummary());
        try (var c = db.open(); var s = c.createStatement(); var rs = s.executeQuery("SELECT COUNT(*) FROM manual_review WHERE run_id <> ''")) {
            rs.next(); assertEquals(0, rs.getInt(1));
        }
    }
    @Test public void managementRevokesStoredRuleWithoutChangingItsEvidence() throws Exception {
        ManualReviewStore store = new ManualReviewStore(db()); LinkRecord r = record();
        store.save(r, "", "已标记误报", "复核通过", 0, false);
        ManualReview original = store.list().get(0);
        store.revoke(original, "重新评估"); store.apply(r, "next");
        assertEquals("已撤销，待确认", r.manualSummary());
        assertEquals(original.evidence, r.manualReview.evidence);
        assertEquals("已标记误报", r.manualReview.decision);
        assertFalse(original.revoked);
        ManualReviewStore restarted = new ManualReviewStore(db()); restarted.refresh();
        restarted.apply(r, "next"); assertTrue(r.manualReview.revoked);
    }
    @Test public void auditFailureRollsBackRuleAndKeepsCachedDecision() throws Exception {
        AppDatabase db = db(); ManualReviewStore store = new ManualReviewStore(db); LinkRecord r = record();
        store.save(r, "", "已确认问题", "原判断", 0, false);
        try (var c = db.open(); var s = c.createStatement()) {
            s.execute("ALTER TABLE manual_review_event ADD CONSTRAINT reject_new CHECK (content NOT LIKE '%拒绝写入%')");
        }
        assertThrows(java.io.IOException.class, () -> store.save(r, "", "已忽略", "拒绝写入", 0, false));
        assertEquals("已确认问题", r.manualSummary());
        store.refresh(); store.apply(r, "next"); assertEquals("已确认问题", r.manualSummary());
    }
    @Test public void invalidInputDoesNotPersist() throws Exception {
        ManualReviewStore store = new ManualReviewStore(db());
        assertThrows(IllegalArgumentException.class, () -> store.save(record(), "", "已忽略", "字".repeat(2001), 0, false));
        assertThrows(IllegalArgumentException.class, () -> store.save(record(), "", "invalid", "备注", 0, false));
        assertThrows(IllegalArgumentException.class, () -> store.save(record(), "", "已忽略", "备注", 1, false));
        store.refresh(); LinkRecord r = record(); store.apply(r, ""); assertNull(r.manualReview);
    }

    @Test public void optionalNotesPersistAndRevokeWithoutChangingAutomaticEvidence() throws Exception {
        AppDatabase database = db(); ManualReviewStore store = new ManualReviewStore(database);
        LinkRecord r = record();
        for (String note : Arrays.asList(null, "", "   ")) {
            store.save(r, "run-a", "已确认问题", note, 0, false);
            assertEquals("", r.manualReview.note);
            assertEquals(430, r.status); assertEquals(LinkRecord.Level.WARN, r.level);
        }
        ManualReviewStore restarted = new ManualReviewStore(database); restarted.refresh(); restarted.apply(r, "run-a");
        assertEquals("", r.manualReview.note);
        restarted.revoke(r.manualReview, ""); restarted.apply(r, "run-a");
        assertTrue(r.manualReview.revoked); assertEquals("", r.manualReview.note);
        restarted.save(r, "run-a", "已确认问题", null, 0, true);
        assertEquals("", r.manualReview.note);
        assertThrows(IllegalArgumentException.class, () -> restarted.revoke(r.manualReview, "字".repeat(2001)));
    }
}
