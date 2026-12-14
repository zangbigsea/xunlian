package io.github.xunlian.crawler;

import static org.junit.Assert.*;
import io.github.xunlian.browser.*;
import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.http.HttpFetcher;
import io.github.xunlian.model.*;
import io.github.xunlian.storage.*;
import io.github.xunlian.report.ReportExporter;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

/**
 * 验证有界异常复查、来源页接口触发、覆盖不足与未复现保护，以及整改历史与报告隔离。
 *
 * @author zanghaibin
 */
public class RecheckTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));
    private static final String ROOT = "https://site.test/";

    private Crawler.Summary summary() {
        Crawler.Summary summary = new Crawler.Summary();
        summary.site = "site.test";
        summary.startUrl = ROOT;
        summary.config = new CrawlConfig();
        summary.config.startUrl = ROOT;
        summary.config.renderMode = CrawlConfig.RenderMode.OFF;
        summary.config.delayMs = 0;
        summary.config.threads = 1;
        summary.finished = true;
        return summary;
    }
    private LinkRecord page(String path, LinkRecord.Level level) {
        LinkRecord record = new LinkRecord("site.test", ROOT + path, true);
        record.level = level;
        record.status = level == LinkRecord.Level.BROKEN ? 404 : 200;
        record.error = level.label;
        return record;
    }
    private LinkRecord api() {
        LinkRecord record = page("api", LinkRecord.Level.BROKEN);
        record.browserNetwork = true;
        record.requestMethod = "POST";
        record.requestType = "Fetch";
        record.addSource(ROOT + "source");
        return record;
    }
    private RecheckPlan.SitePlan plan(Crawler.Summary summary, List<LinkRecord> records) {
        return RecheckPlan.create(new ScanHistoryStore.Snapshot(List.of(summary), records), "original-id", "整改前",
                true, true, true, false).sites.get(0);
    }
    private Crawler run(RecheckPlan.SitePlan plan, FakeFetcher fetcher, BrowserPool browser) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        Crawler crawler = new Crawler(plan.config, new Crawler.Listener() {
            public void onLog(String message) {}
            public void onIssue(LinkRecord record) {}
            public void onFinished(boolean stopped) { done.countDown(); }
        }, fetcher, browser, plan);
        crawler.start();
        try { assertTrue(done.await(5, TimeUnit.SECONDS)); }
        finally { if (!crawler.summary().finished) crawler.stop(); }
        return crawler;
    }

    @Test public void visitsOnlySelectedPagesWithoutRevisitingRootOrFollowingLinks() throws Exception {
        LinkRecord old = page("bad", LinkRecord.Level.BROKEN);
        var plan = plan(summary(), List.of(old, page("healthy", LinkRecord.Level.OK)));
        FakeFetcher fetcher = new FakeFetcher();
        Crawler crawler = run(plan, fetcher, null);
        assertEquals(List.of(ROOT + "bad"), fetcher.requests);
        assertEquals(1, crawler.getAllRecords().size());
        assertEquals("已恢复", crawler.getAllRecords().get(0).recheckOutcome);
        assertEquals(1, crawler.summary().recheckRecovered);
        assertEquals(404, old.status);
        assertEquals(LinkRecord.Level.BROKEN, old.level);
    }

    @Test public void replaysSourcePageButNeverDirectlyRequestsPostEndpoint() throws Exception {
        var plan = plan(summary(), List.of(api()));
        FakeFetcher fetcher = new FakeFetcher();
        FakeBrowser browser = new FakeBrowser(plan.config, true, true, false);
        Crawler crawler = run(plan, fetcher, browser);
        assertEquals(List.of(ROOT + "source"), fetcher.requests);
        assertEquals(List.of(ROOT + "source"), browser.rendered);
        assertEquals(1, crawler.summary().recheckRecovered);
        LinkRecord request = crawler.getAllRecords().stream().filter(r -> r.browserNetwork).findFirst().orElseThrow();
        assertEquals("POST", request.requestMethod);
        assertEquals(200, request.status);
        assertEquals(404, request.previousStatus);
        assertFalse(crawler.getAllRecords().stream().anyMatch(r -> r.url.endsWith("unrelated")));
    }

    @Test public void missingRequestIsUnverifiedInsteadOfRecovered() throws Exception {
        var plan = plan(summary(), List.of(api()));
        Crawler crawler = run(plan, new FakeFetcher(), new FakeBrowser(plan.config, false, true, false));
        assertEquals(0, crawler.summary().recheckRecovered);
        assertEquals(1, crawler.summary().recheckUnverified);
        assertEquals(1, crawler.summary().warn);
        assertTrue(crawler.getAllRecords().stream().anyMatch(r -> r.browserNetwork
                && r.recheckOutcome.contains("未复现") && r.status == -1));
    }

    @Test public void dynamicFailuresAreSelectedEvenWhenHttpWasNormalAndRemainUnverifiedOnFailure() throws Exception {
        var summary = summary();
        summary.renderFailures = Map.of(ROOT + "dynamic", "TimeoutException");
        var plan = plan(summary, List.of(page("dynamic", LinkRecord.Level.OK)));
        Crawler crawler = run(plan, new FakeFetcher(), new FakeBrowser(plan.config, false, false, false));
        assertEquals(1, crawler.summary().recheckUnverified);
        assertEquals(0, crawler.summary().recheckRecovered);
        assertEquals(LinkRecord.Level.WARN, crawler.getAllRecords().get(0).level);
    }

    @Test public void incompleteSensitiveCoverageCannotBeMarkedRecovered() throws Exception {
        LinkRecord previous = page("sensitive", LinkRecord.Level.WARN);
        previous.contentScan = new ContentScan();
        previous.contentScan.inspect("13800138000", "旧内容");
        var plan = plan(summary(), List.of(previous));
        FakeFetcher fetcher = new FakeFetcher();
        fetcher.binary = true;
        Crawler crawler = run(plan, fetcher, null);
        assertEquals(1, crawler.summary().recheckUnverified);
        assertEquals(0, crawler.summary().recheckRecovered);
    }

    @Test public void sensitiveFindingsRemainRecheckableWithNormalAccess() throws Exception {
        LinkRecord previous = page("sensitive", LinkRecord.Level.OK);
        previous.contentScan = new ContentScan();
        previous.contentScan.inspect("13800138000", "旧内容");
        FakeFetcher fetcher = new FakeFetcher();
        fetcher.sensitive = true;
        Crawler crawler = run(plan(summary(), List.of(previous)), fetcher, null);
        assertEquals(1, crawler.summary().recheckTargets);
        assertEquals(1, crawler.summary().recheckRemaining);
        assertEquals(0, crawler.summary().recheckRecovered);
        assertEquals(0, crawler.summary().warn);
        assertEquals(LinkRecord.Level.OK, crawler.getAllRecords().get(0).level);
        assertTrue(crawler.getAllRecords().get(0).contentScan.hasFindings());
    }

    @Test public void mixedNetworkOutcomesCountEachTargetOnceAndDoNotHideFailure() throws Exception {
        var plan = plan(summary(), List.of(api()));
        Crawler crawler = run(plan, new FakeFetcher(), new FakeBrowser(plan.config, true, true, true));
        assertEquals(1, crawler.summary().recheckTargets);
        assertEquals(0, crawler.summary().recheckRecovered);
        assertEquals(1, crawler.summary().recheckRemaining);
        assertEquals(0, crawler.summary().recheckUnverified);
    }

    @Test public void newHistoryAndReportsKeepComparisonWithoutOverwritingOriginal() throws Exception {
        var summary = summary();
        LinkRecord previous = page("bad", LinkRecord.Level.BROKEN);
        var store = new ScanHistoryStore(new AppDatabase(folder.getRoot().toPath().resolve("history")));
        String original = store.start("original", "手动检测");
        store.save(original, List.of(summary), List.of(previous), false);
        var plan = RecheckPlan.create(store.load(original), original, "original", true, true, true, false).sites.get(0);
        Crawler crawler = run(plan, new FakeFetcher(), null);
        String retry = store.start("retry", "异常复查");
        store.save(retry, List.of(crawler.summary()), crawler.getAllRecords(), false);
        assertEquals(404, store.load(original).records().get(0).status);
        var snapshot = store.load(retry);
        assertEquals("已恢复", snapshot.records().get(0).recheckOutcome);
        assertEquals(original, snapshot.records().get(0).recheckSourceId);
        assertEquals(1, snapshot.summaries().get(0).recheckRecovered);
        Path html = folder.getRoot().toPath().resolve("retry.html"), csv = folder.getRoot().toPath().resolve("retry.csv");
        ReportExporter.exportHtml(html.toFile(), List.of(), snapshot.summaries(), snapshot.records());
        ReportExporter.exportCsv(csv.toFile(), snapshot.records());
        for (Path output : List.of(html, csv)) {
            String text = Files.readString(output);
            assertTrue(text.contains("整改复查"));
            assertTrue(text.contains("已恢复"));
            assertTrue(text.contains(original));
        }
    }

    @Test public void earlyStopRequiresCompletedTargetsAndDoesNotApplyToFailedPages() {
        LinkRecord target = api();
        var sourcePlan = plan(summary(), List.of(target));
        var complete = sourcePlan.completionForPage(ROOT + "source");
        assertNotNull(complete);
        assertFalse(complete.test(List.of()));
        assertFalse(complete.test(List.of(new BrowserNetworkRequest(ROOT + "api", "POST", "Fetch", ROOT + "source", 200, "application/json", false, null))));
        assertTrue(complete.test(List.of(new BrowserNetworkRequest(ROOT + "api", "POST", "Fetch", ROOT + "source", 200, "application/json", true, null))));
        var failedSummary = summary();
        failedSummary.renderFailures = Map.of(ROOT + "source", "timeout");
        assertNull(plan(failedSummary, List.of(target)).completionForPage(ROOT + "source"));
    }

    @Test public void rangeAndConfirmedWarningExclusionAreRespected() {
        var summary = summary();
        LinkRecord confirmed = page("confirmed", LinkRecord.Level.WARN);
        confirmed.browserResult = "浏览器可访问（主文档 HTTP 200）";
        var snapshot = new ScanHistoryStore.Snapshot(List.of(summary), List.of(confirmed, page("bad", LinkRecord.Level.BROKEN)));
        assertEquals(0, RecheckPlan.create(snapshot, "id", "name", false, false, false, false).targetCount());
        assertEquals(1, RecheckPlan.create(snapshot, "id", "name", true, true, false, true).targetCount());
        assertEquals(2, RecheckPlan.create(snapshot, "id", "name", true, true, false, false).targetCount());
    }

    /**
     * 记录直接请求，返回带有未选子链接的正常页面，验证复查不会扩展范围。
     *
     * @author zanghaibin
     */
    private static final class FakeFetcher extends HttpFetcher {
        final List<String> requests = new CopyOnWriteArrayList<>();
        boolean binary;
        boolean sensitive;
        FakeFetcher() { super(1000, false); }
        @Override public Response request(String url, String method, boolean body) {
            assertEquals("GET", method);
            requests.add(url);
            Response response = new Response();
            response.status = 200;
            response.finalUrl = url;
            response.contentType = binary ? "application/pdf" : "text/html";
            if (!binary) {
                response.body = ("<html><body><a href='/not-selected'>child</a>"
                        + (sensitive ? "13800138000" : "") + "</body></html>").getBytes(StandardCharsets.UTF_8);
                response.charset = "UTF-8";
            }
            return response;
        }
    }

    /**
     * 模拟来源页自然产生的接口观测结果，无额外请求，并覆盖失败与未复现场景。
     *
     * @author zanghaibin
     */
    private static final class FakeBrowser extends BrowserPool {
        final List<String> rendered = new ArrayList<>();
        final boolean emit, success, mixed;
        FakeBrowser(CrawlConfig config, boolean emit, boolean success, boolean mixed) {
            super(config, message -> {});
            this.emit = emit; this.success = success; this.mixed = mixed;
        }
        @Override public RenderResult renderAndExtract(String url, Consumer<String> onLink,
                java.util.function.Predicate<List<BrowserNetworkRequest>> complete) {
            return renderAndExtract(url, onLink);
        }
        @Override public RenderResult renderAndExtract(String url, Consumer<String> onLink) {
            rendered.add(url);
            RenderResult result = new RenderResult();
            result.completed = success;
            if (!success) result.failureReason = "模拟超时";
            onLink.accept(ROOT + "not-selected");
            if (emit) result.networkRequests.add(new BrowserNetworkRequest(ROOT + "api", "POST", "Fetch", url, 200, "application/json", true, null));
            if (mixed) result.networkRequests.add(new BrowserNetworkRequest(ROOT + "api", "POST", "Fetch", url, 500, "application/json", true, null));
            result.networkRequests.add(new BrowserNetworkRequest(ROOT + "unrelated", "GET", "Fetch", url, 200, "application/json", true, null));
            return result;
        }
    }
}
