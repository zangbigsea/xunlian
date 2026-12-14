package io.github.xunlian.crawler;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.http.HttpFetcher;
import io.github.xunlian.browser.BrowserPool;
import io.github.xunlian.model.LinkRecord;
import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 验证暂停任务边界、活动请求中断恢复、延迟重试及浏览器页面重做不会丢失或重复计数。
 *
 * @author zanghaibin
 */
public class CrawlerCheckpointTest {
    @Test public void awaitStoppedWaitsForInterruptedRequestToActuallyFinish() throws Exception {
        CountDownLatch started = new CountDownLatch(1), interrupted = new CountDownLatch(1), release = new CountDownLatch(1);
        HttpFetcher fetcher = new HttpFetcher(1000, false) {
            @Override public Response request(String url, String method, boolean body) {
                started.countDown();
                boolean done = false;
                while (!done) {
                    try { release.await(); done = true; }
                    catch (InterruptedException ex) { interrupted.countDown(); }
                }
                return response(url, "done");
            }
        };
        Crawler crawler = new Crawler(config(), new Events(), fetcher, null);
        ExecutorService waiter = Executors.newSingleThreadExecutor();
        try {
            crawler.start();
            assertTrue(started.await(3, TimeUnit.SECONDS));
            crawler.stop();
            assertTrue(interrupted.await(3, TimeUnit.SECONDS));
            Future<?> result = waiter.submit(() -> { crawler.awaitStopped(); return null; });
            try {
                result.get(100, TimeUnit.MILLISECONDS);
                fail("请求仍在收尾，不能提前完成等待");
            } catch (TimeoutException expected) { /* 验证仍在等待。 */ }
            release.countDown();
            result.get(3, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            crawler.stop();
            waiter.shutdownNow();
        }
    }

    private CrawlConfig config() {
        CrawlConfig c = new CrawlConfig(); c.startUrl = "http://example.test/";
        c.threads = 1; c.delayMs = 0; c.renderMode = CrawlConfig.RenderMode.OFF; return c;
    }
    private Crawler.Checkpoint roundTrip(Crawler.Checkpoint point) {
        var gson = new com.google.gson.GsonBuilder().excludeFieldsWithModifiers(
                java.lang.reflect.Modifier.STATIC, java.lang.reflect.Modifier.PRIVATE).create();
        return gson.fromJson(gson.toJson(point), Crawler.Checkpoint.class);
    }
    @Test public void pauseDrainsCurrentRequestThenContinuesWithoutDuplicates() throws Exception {
        CrawlConfig cfg = config(); Fetcher fetcher = new Fetcher(true); Events events = new Events();
        Crawler crawler = new Crawler(cfg, events, fetcher, null);
        try {
            crawler.start(); assertTrue(fetcher.slowStarted.await(3, TimeUnit.SECONDS));
            crawler.pause(); fetcher.release.countDown();
            awaitQuiescent(crawler); Thread.sleep(100);
            assertEquals(0, fetcher.later.get()); assertFalse(crawler.summary().finished);
            assertEquals(0, crawler.summary().httpActive); assertTrue(crawler.summary().httpQueued > 0);
            crawler.resume(); assertTrue(events.finished.await(3, TimeUnit.SECONDS));
            assertEquals(4, crawler.summary().checked); assertEquals(1, events.finishes.get());
        } finally { fetcher.release.countDown(); crawler.stop(); }
    }
    @Test public void snapshotDuringActiveRequestRestartsOnlyUnfinishedFrontier() throws Exception {
        CrawlConfig cfg = config(); Fetcher first = new Fetcher(true); Events original = new Events();
        Crawler crawler = new Crawler(cfg, original, first, null); Crawler recovered = null;
        try {
            crawler.start(); assertTrue(first.slowStarted.await(3, TimeUnit.SECONDS));
            Crawler.Checkpoint point = roundTrip(crawler.checkpoint());
            crawler.stop();
            assertEquals(LinkRecord.Level.PENDING, point.records.values().stream().filter(r -> r.url.endsWith("/later")).findFirst().orElseThrow().level);
            Fetcher second = new Fetcher(false); Events resumed = new Events();
            recovered = new Crawler(point.config, resumed, second, null); recovered.restoreFrom(point); recovered.start();
            assertTrue(resumed.finished.await(3, TimeUnit.SECONDS));
            assertEquals(0, second.root.get()); assertEquals(0, second.done.get());
            assertEquals(1, second.slow.get()); assertEquals(1, second.later.get());
            assertEquals(4, recovered.summary().checked); assertEquals(4, recovered.getAllRecords().size());
            assertEquals(1, resumed.finishes.get());
        } finally { first.release.countDown(); crawler.stop(); if (recovered != null) recovered.stop(); }
    }
    @Test public void stopWakesPausedWorkersWithoutStartingQueuedRequest() throws Exception {
        Fetcher first = new Fetcher(true); Events events = new Events(); Crawler crawler = new Crawler(config(), events, first, null);
        try {
            crawler.start(); assertTrue(first.slowStarted.await(3, TimeUnit.SECONDS)); crawler.pause();
            first.release.countDown(); awaitQuiescent(crawler); crawler.stop();
            assertTrue(events.finished.await(3, TimeUnit.SECONDS));
            assertEquals(0, first.later.get()); assertEquals(1, events.finishes.get());
        } finally { first.release.countDown(); crawler.stop(); }
    }
    @Test public void browserRestartAtPageLimitKeepsSingleCheckedAndParsedPage() throws Exception {
        CrawlConfig cfg = config(); cfg.maxPages = 1; cfg.renderMode = CrawlConfig.RenderMode.ALL;
        SinglePage fetcher = new SinglePage(); Browser blocked = new Browser(cfg, true); Events first = new Events();
        Crawler crawler = new Crawler(cfg, first, fetcher, blocked); Crawler recovered = null;
        try {
            crawler.start(); assertTrue(blocked.started.await(3, TimeUnit.SECONDS));
            Crawler.Checkpoint point = roundTrip(crawler.checkpoint()); crawler.stop();
            Events second = new Events(); Browser browser = new Browser(cfg, false);
            recovered = new Crawler(point.config, second, new SinglePage(), browser); recovered.restoreFrom(point); recovered.start();
            assertTrue(second.finished.await(3, TimeUnit.SECONDS));
            assertEquals(1, browser.calls.get()); assertEquals(1, recovered.summary().checked);
            assertEquals(1, recovered.summary().pagesParsed); assertEquals(1, recovered.summary().renderedPages);
        } finally { blocked.release.countDown(); crawler.stop(); if (recovered != null) recovered.stop(); }
    }
    @Test public void delayedRetryRetainsAttemptBudgetAcrossRestart() throws Exception {
        CrawlConfig cfg = config(); RateLimited first = new RateLimited(); Events events = new Events();
        Crawler crawler = new Crawler(cfg, events, first, null); Crawler recovered = null;
        try {
            crawler.start();
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (crawler.summary().retryQueued == 0 && System.nanoTime() < until) Thread.sleep(10);
            assertEquals(1, crawler.summary().retryQueued);
            var point = roundTrip(crawler.checkpoint()); crawler.stop();
            point.httpJobs.values().forEach(j -> j.readyAt = 0);
            RateLimited next = new RateLimited(); next.delay = "0"; Events second = new Events();
            recovered = new Crawler(point.config, second, next, null); recovered.restoreFrom(point); recovered.start();
            assertTrue(second.finished.await(3, TimeUnit.SECONDS));
            assertEquals(2, next.calls.get()); assertEquals(1, recovered.summary().checked);
        } finally { crawler.stop(); if (recovered != null) recovered.stop(); }
    }
    @Test public void finishedCheckpointIsReadOnlyAndDoesNotRestartRequests() throws Exception {
        CrawlConfig cfg = config(); SinglePage fetcher = new SinglePage(); Events events = new Events();
        Crawler first = new Crawler(cfg, events, fetcher, null);
        first.start(); assertTrue(events.finished.await(3, TimeUnit.SECONDS));
        var point = roundTrip(first.checkpoint());
        Fetcher next = new Fetcher(false); Events restoredEvents = new Events();
        Crawler restored = new Crawler(cfg, restoredEvents, next, null); restored.restoreFrom(point); restored.start();
        assertTrue(restored.summary().finished); assertEquals(1, restored.summary().checked);
        assertEquals(0, next.root.get()); assertEquals(0, restoredEvents.finishes.get());
    }
    @Test public void restoredContentSaltPreventsDuplicateSensitiveEvidence() {
        var first = new io.github.xunlian.model.ContentScan(); first.inspect("手机号：13812345678", "source");
        String original = io.github.xunlian.model.ContentScan.checkpointSalt();
        io.github.xunlian.model.ContentScan.restoreCheckpointSalt("simulated-new-process");
        io.github.xunlian.model.ContentScan.restoreCheckpointSalt(original);
        var again = new io.github.xunlian.model.ContentScan(); again.inspect("手机号：13812345678", "source");
        first.merge(again); assertTrue(first.summary().contains("手机号 1 个"));
    }
    @Test public void browserPostObservationIsMergedWithoutDirectReplayOrDoubleCounting() throws Exception {
        CrawlConfig cfg = config(); cfg.renderMode = CrawlConfig.RenderMode.ALL;
        Browser blocked = new Browser(cfg, true); Events original = new Events();
        Crawler first = new Crawler(cfg, original, new SinglePage(), blocked); Crawler recovered = null;
        try {
            first.start(); assertTrue(blocked.started.await(3, TimeUnit.SECONDS));
            var point = roundTrip(first.checkpoint()); first.stop();
            var observed = new LinkRecord("example.test", "http://example.test/api", true);
            observed.browserNetwork = true; observed.requestMethod = "POST"; observed.requestType = "XHR";
            observed.status = 200; observed.level = LinkRecord.Level.WARN;
            observed.contentScan = new io.github.xunlian.model.ContentScan();
            observed.contentScan.inspect("13812345678", "response");
            point.records.put(String.join("\0", "browser-network", "XHR", "POST", observed.url, "200", "true", "null"), observed);
            Events events = new Events(); Fetcher fetcher = new Fetcher(false);
            recovered = new Crawler(cfg, events, fetcher, new NetworkBrowser(cfg));
            recovered.restoreFrom(roundTrip(point)); recovered.start();
            assertTrue(events.finished.await(3, TimeUnit.SECONDS));
            assertEquals(5, recovered.summary().checked); // 页面 4 个及同一个接口观测 1 个
            assertEquals(1, recovered.summary().warn);
            assertEquals(1, recovered.getAllRecords().stream().filter(r -> r.browserNetwork).count());
            LinkRecord api = recovered.getAllRecords().stream().filter(r -> r.browserNetwork).findFirst().orElseThrow();
            assertTrue(api.contentSummary().contains("手机号 1 个"));
        } finally { blocked.release.countDown(); first.stop(); if (recovered != null) recovered.stop(); }
    }
    /**
     * 只返回页面自然触发的 POST 观测，不向接口发送任何额外请求。
     * @author zanghaibin
     */
    private static class NetworkBrowser extends BrowserPool {
        NetworkBrowser(CrawlConfig c) { super(c, message -> {}); }
        public RenderResult renderAndExtract(String url, java.util.function.Consumer<String> link) {
            RenderResult result = new RenderResult(); result.completed = true;
            var scan = new io.github.xunlian.model.ContentScan(); scan.inspect("13812345678", "response");
            result.networkRequests.add(new io.github.xunlian.browser.BrowserNetworkRequest(
                    "http://example.test/api", "POST", "XHR", url, 200, "application/json", true, null, scan));
            return result;
        }
    }
    @Test public void restoredRecordsDoNotShareMutableCollectionsWithCheckpoint() throws Exception {
        CrawlConfig cfg = config(); Events events = new Events(); Crawler first = new Crawler(cfg, events, new SinglePage(), null);
        first.start(); assertTrue(events.finished.await(3, TimeUnit.SECONDS));
        var point = roundTrip(first.checkpoint());
        Crawler restored = new Crawler(cfg, new Events(), new SinglePage(), null); restored.restoreFrom(point);
        LinkRecord source = point.records.values().iterator().next();
        source.addSource("https://unexpected.test/"); source.urlAliases.add("https://alias.test/");
        LinkRecord live = restored.getAllRecords().get(0);
        assertFalse(live.sources.contains("https://unexpected.test/")); assertTrue(live.urlAliases.isEmpty());
        var pool = Executors.newFixedThreadPool(4);
        try {
            for (int i = 0; i < 100; i++) { final int n = i; pool.submit(() -> live.addSource("https://source.test/" + n)); }
            pool.shutdown(); assertTrue(pool.awaitTermination(3, TimeUnit.SECONDS));
            assertEquals(100, live.sources.size());
            assertEquals(100, restored.checkpoint().records.values().iterator().next().sources.size());
        } finally { pool.shutdownNow(); }
    }
    private void awaitQuiescent(Crawler c) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!c.isQuiescent() && System.nanoTime() < until) Thread.sleep(10);
        assertTrue(c.isQuiescent());
    }
    /**
     * 记录结束次数，验证恢复与取消只完成一次。
     * @author zanghaibin
     */
    private static class Events implements Crawler.Listener {
        final CountDownLatch finished = new CountDownLatch(1); final AtomicInteger finishes = new AtomicInteger();
        public void onIssue(LinkRecord r) {} public void onLog(String s) {}
        public void onFinished(boolean stopped) { finishes.incrementAndGet(); finished.countDown(); }
    }
    /**
     * 生成已完成页面与一个可控的进行中请求。
     * @author zanghaibin
     */
    private static class Fetcher extends HttpFetcher {
        final boolean block; final CountDownLatch slowStarted = new CountDownLatch(1), release = new CountDownLatch(1);
        final AtomicInteger root = new AtomicInteger(), done = new AtomicInteger(), slow = new AtomicInteger(), later = new AtomicInteger();
        Fetcher(boolean block) { super(1000, false); this.block = block; }
        public Response request(String url, String method, boolean body) {
            if (url.endsWith("/")) root.incrementAndGet();
            if (url.endsWith("/done")) done.incrementAndGet();
            if (url.endsWith("/later")) later.incrementAndGet();
            if (url.endsWith("/slow")) {
                slow.incrementAndGet(); slowStarted.countDown();
                if (block) try { release.await(); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            }
            return response(url, url.endsWith("/") ? "<a href='/done'>done</a><a href='/slow'>slow</a><a href='/later'>later</a>" : "ok");
        }
    }
    /**
     * 提供无额外链接的浏览器来源页面。
     * @author zanghaibin
     */
    private static class SinglePage extends HttpFetcher {
        SinglePage() { super(1000, false); }
        public Response request(String url, String method, boolean body) { return response(url, "<body>page</body>"); }
    }
    /**
     * 模拟需要保存剩余重试预算的限流响应。
     * @author zanghaibin
     */
    private static class RateLimited extends SinglePage {
        final AtomicInteger calls = new AtomicInteger(); String delay = "30";
        public Response request(String url, String method, boolean body) {
            calls.incrementAndGet(); Response r = super.request(url, method, body); r.status = 503; r.retryAfter = delay; return r;
        }
    }
    /**
     * 在浏览器页面执行中保持阻塞，验证恢复会重新处理该页。
     * @author zanghaibin
     */
    private static class Browser extends BrowserPool {
        final boolean block; final CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        final AtomicInteger calls = new AtomicInteger();
        Browser(CrawlConfig c, boolean block) { super(c, message -> {}); this.block = block; }
        public RenderResult renderAndExtract(String url, java.util.function.Consumer<String> link) throws InterruptedException {
            calls.incrementAndGet(); started.countDown(); if (block) release.await();
            RenderResult r = new RenderResult(); r.completed = true; return r;
        }
        @Override public void close() { release.countDown(); }
    }
    private static HttpFetcher.Response response(String url, String text) {
        var r = new HttpFetcher.Response(); r.status = 200; r.finalUrl = url; r.contentType = "text/html";
        r.charset = "UTF-8"; r.body = text.getBytes(StandardCharsets.UTF_8); return r;
    }
}
