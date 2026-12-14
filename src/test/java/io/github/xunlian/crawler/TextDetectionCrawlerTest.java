package io.github.xunlian.crawler;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.http.HttpFetcher;
import io.github.xunlian.model.*;
import io.github.xunlian.storage.ScanHistoryStore;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * 验证词库检测在原号码检测关闭时仍获取正文，保持链接访问级别，并进入异常复检范围。
 *
 * @author zanghaibin
 */
public class TextDetectionCrawlerTest {
    @Test public void backlogBeyondOldQueueCapacityStillFinishesLinksAndAllowsNextSite() throws Exception {
        var release = new CountDownLatch(1);
        var modelEntered = new CountDownLatch(1);
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes(); modelEntered.countDown();
            try { release.await(20, TimeUnit.SECONDS); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            byte[] body = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"{\\\"findings\\\":[]}\"}}]}".getBytes(StandardCharsets.UTF_8);
            try { exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body); }
            finally { exchange.close(); }
        });
        server.start();
        var cfg = new CrawlConfig().copyForSite("https://example.test/");
        cfg.renderMode = CrawlConfig.RenderMode.OFF; cfg.delayMs = 0; cfg.checkSensitiveContent = false;
        cfg.textDetection.modelEnabled = true; cfg.textDetection.model = "test";
        cfg.textDetection.endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/chat/completions";
        var linksDone = new CountDownLatch(1); var allDone = new CountDownLatch(1);
        var linkEvents = new java.util.concurrent.atomic.AtomicInteger();
        var crawler = new Crawler(cfg, new Crawler.Listener() {
            public void onLog(String message) {}
            public void onIssue(LinkRecord record) {}
            public void onLinksFinished() { linkEvents.incrementAndGet(); linksDone.countDown(); }
            public void onFinished(boolean stopped) { allDone.countDown(); }
        }, new HttpFetcher(1000, false) {
            @Override public Response request(String url, String method, boolean body) {
                var response = new Response(); response.status = 200; response.finalUrl = url;
                response.contentType = "text/html"; response.charset = "UTF-8";
                var html = new StringBuilder("<p>普通测试正文</p>");
                if (url.equals(cfg.startUrl)) for (int i = 0; i < 300; i++) html.append("<a href='/page-").append(i).append("'>子页</a>");
                response.body = html.toString().getBytes(StandardCharsets.UTF_8); return response;
            }
        }, null);
        var secondCfg = cfg.copyForSite("https://second.test/"); secondCfg.textDetection.modelEnabled = false;
        var secondDone = new CountDownLatch(1);
        var second = new Crawler(secondCfg, new Crawler.Listener() {
            public void onLog(String message) {}
            public void onIssue(LinkRecord record) {}
            public void onFinished(boolean stopped) { secondDone.countDown(); }
        }, new FakeFetcher(), null);
        try {
            crawler.start(); assertTrue(modelEntered.await(5, TimeUnit.SECONDS));
            assertTrue("校对积压超过 256 条时仍应完成链接扫描", linksDone.await(10, TimeUnit.SECONDS));
            assertEquals(301, crawler.summary().checked);
            assertTrue(crawler.summary().linksFinished); assertFalse(crawler.summary().finished);
            assertTrue(crawler.summary().textQueued > 256); assertEquals(1, allDone.getCount());
            assertFalse(crawler.checkpoint().textUrls.isEmpty());
            second.start(); assertTrue("下一站不等待上一站的模型响应", secondDone.await(3, TimeUnit.SECONDS));
            assertEquals(1, allDone.getCount());
            release.countDown(); assertTrue(allDone.await(10, TimeUnit.SECONDS));
            crawler.awaitStopped();
            assertEquals(1, linkEvents.get()); assertEquals(0, crawler.summary().pending);
            assertEquals(301, crawler.summary().textCompleted);
            assertTrue(crawler.checkpoint().textUrls.isEmpty());
        } finally {
            release.countDown(); crawler.stop(); second.stop(); server.stop(0);
            crawler.awaitStopped(); second.awaitStopped();
        }
    }

    @Test public void externalPagesAndRedirectsOnlyCheckLinks() throws Exception {
        var cfg = new CrawlConfig().copyForSite("https://example.test/");
        cfg.renderMode = CrawlConfig.RenderMode.OFF; cfg.delayMs = 0; cfg.checkExternal = true;
        cfg.checkSensitiveContent = true; cfg.textDetection.dictionaryEnabled = true;
        cfg.textDetection.rulesCsv = "错词,正词,错别字,提示,\n";
        var done = new CountDownLatch(1);
        var crawler = new Crawler(cfg, new Crawler.Listener() {
            public void onLog(String message) {}
            public void onIssue(LinkRecord record) {}
            public void onFinished(boolean stopped) { done.countDown(); }
        }, new HttpFetcher(1000, false) {
            @Override public Response request(String url, String method, boolean body) {
                var response = new Response(); response.status = 200;
                response.finalUrl = url.endsWith("/redirect") ? "https://outside.test/target" : url;
                response.contentType = "text/html"; response.charset = "UTF-8";
                String html = "<p>错词 19812348299</p>";
                if (url.equals(cfg.startUrl)) html += "<a href='https://outside.test/page'>站外</a><a href='/redirect'>跳转</a>";
                // 即使抓取器返回了站外正文，也不能将其提交到内容检测。
                response.body = html.getBytes(StandardCharsets.UTF_8); return response;
            }
        }, null);
        try {
            crawler.start(); assertTrue(done.await(5, TimeUnit.SECONDS));
            var records = crawler.checkpoint().records.values();
            assertEquals(3, records.size());
            for (var record : records) {
                assertEquals(200, record.status);
                if (record.url.equals(cfg.startUrl)) {
                    assertTrue(record.hasTextFindings()); assertTrue(record.contentScan.hasFindings());
                } else {
                    assertNull(record.contentScan); assertNull(record.textScan);
                    assertEquals(Boolean.FALSE, record.contentDetectionEnabled);
                    assertEquals(Boolean.FALSE, record.textDetectionEnabled);
                }
            }
        } finally { crawler.stop(); }
    }

    @Test public void restoresAnAlreadyFetchedPageWhoseTextWasStillQueued() throws Exception {
        var cfg = new CrawlConfig().copyForSite("https://example.test/"); cfg.renderMode = CrawlConfig.RenderMode.OFF;
        cfg.delayMs = 0; cfg.checkSensitiveContent = false; cfg.textDetection.dictionaryEnabled = true;
        cfg.textDetection.rulesCsv += "错词,正词,错别字,提示,\n";
        var point = new Crawler.Checkpoint(); point.config = cfg; point.summary = new Crawler.Summary(); point.summary.startUrl = cfg.startUrl;
        var old = new LinkRecord("example.test", cfg.startUrl, true); old.level = LinkRecord.Level.OK; old.status = 200;
        point.records.put(old.url, old); point.textUrls.add(old.url);
        var done = new CountDownLatch(1); var issues = new CopyOnWriteArrayList<LinkRecord>();
        var crawler = new Crawler(cfg, new Crawler.Listener() {
            public void onLog(String message) {}
            public void onIssue(LinkRecord r) { issues.add(r); }
            public void onFinished(boolean stopped) { done.countDown(); }
        }, new FakeFetcher(), null);
        try {
            crawler.restoreFrom(point); crawler.start(); assertTrue(done.await(5, TimeUnit.SECONDS));
            assertEquals(1, issues.size()); assertTrue(issues.get(0).hasTextFindings());
        } finally { crawler.stop(); }
    }
    @Test public void stoppingSlowModelMarksPendingCoverageIncomplete() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            entered.countDown(); try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            exchange.close();
        }); server.start();
        var cfg = new CrawlConfig().copyForSite("https://example.test/"); cfg.renderMode = CrawlConfig.RenderMode.OFF; cfg.delayMs = 0;
        cfg.textDetection.modelEnabled = true; cfg.textDetection.model = "test";
        cfg.textDetection.endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/chat/completions";
        var crawler = new Crawler(cfg, new Crawler.Listener() {
            public void onLog(String message) {}
            public void onIssue(LinkRecord r) {}
            public void onFinished(boolean stopped) {}
        }, new FakeFetcher(), null);
        try {
            crawler.start(); assertTrue(entered.await(3, TimeUnit.SECONDS)); crawler.stop();
            var record = crawler.checkpoint().records.values().iterator().next();
            assertNotNull(record.textScan); assertTrue(record.textScan.partial); assertEquals(0, record.textScan.pendingTasks);
            assertTrue(record.textScan.modelState.contains("未完成")); assertTrue(crawler.summary().stopped);
        } finally { release.countDown(); crawler.stop(); server.stop(0); }
    }
    @Test public void slowModelDoesNotBlockLinkDiscoveryAndCompletionWaitsForTextQueue() throws Exception {
        var release = new CountDownLatch(1); var modelEntered = new CountDownLatch(1); var childFetched = new CountDownLatch(1);
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes(); modelEntered.countDown();
            try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            byte[] body = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"{\\\"findings\\\":[]}\"}}]}".getBytes(StandardCharsets.UTF_8);
            try { exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body); } finally { exchange.close(); }
        }); server.start();
        var cfg = new CrawlConfig().copyForSite("https://example.test/"); cfg.threads = 1; cfg.delayMs = 0; cfg.maxPages = 2;
        cfg.renderMode = CrawlConfig.RenderMode.OFF; cfg.checkSensitiveContent = false; cfg.textDetection.modelEnabled = true;
        cfg.textDetection.endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/chat/completions"; cfg.textDetection.model = "test";
        var done = new CountDownLatch(1); var fetcher = new FakeFetcher(); fetcher.childFetched = childFetched;
        var crawler = new Crawler(cfg, new Crawler.Listener() {
            public void onLog(String message) {}
            public void onIssue(LinkRecord record) {}
            public void onFinished(boolean stopped) { done.countDown(); }
        }, fetcher, null);
        try {
            crawler.start(); assertTrue(modelEntered.await(3, TimeUnit.SECONDS));
            assertTrue("单个 HTTP 线程不应被模型响应阻塞", childFetched.await(2, TimeUnit.SECONDS));
            assertEquals(1, done.getCount()); assertFalse(crawler.checkpoint().textUrls.isEmpty());
            release.countDown(); assertTrue(done.await(5, TimeUnit.SECONDS));
            assertTrue(crawler.checkpoint().textUrls.isEmpty());
        } finally { release.countDown(); crawler.stop(); server.stop(0); }
    }
    @Test public void dictionaryFindingsDoNotChangeAccessStatusAndCanBeRechecked() throws Exception {
        CrawlConfig cfg = new CrawlConfig().copyForSite("https://example.test/");
        cfg.renderMode = CrawlConfig.RenderMode.OFF; cfg.delayMs = 0; cfg.threads = 1; cfg.maxPages = 1;
        cfg.checkSensitiveContent = false; cfg.textDetection.dictionaryEnabled = true;
        cfg.textDetection.rulesCsv += "错词,正词,错别字,提示,\n";
        CountDownLatch done = new CountDownLatch(1); List<LinkRecord> issues = new CopyOnWriteArrayList<>();
        Crawler crawler = new Crawler(cfg, new Crawler.Listener() {
            public void onLog(String message) {}
            public void onIssue(LinkRecord r) { issues.add(r); }
            public void onFinished(boolean stopped) { done.countDown(); }
        }, new FakeFetcher(), null);
        try {
            crawler.start(); assertTrue(done.await(5, TimeUnit.SECONDS)); assertEquals(1, issues.size());
            LinkRecord record = issues.get(0); assertTrue(record.hasTextFindings()); assertEquals(LinkRecord.Level.OK, record.level);
            var plan = RecheckPlan.create(new ScanHistoryStore.Snapshot(List.of(crawler.summary()), List.of(record)), "old", "old", false, true, false, true);
            assertEquals(1, plan.targetCount());
        } finally { crawler.stop(); }
    }
    /**
     * 提供本地 HTML 响应，避免向外部网站发出请求。
     * @author zanghaibin
     */
    private static final class FakeFetcher extends HttpFetcher {
        CountDownLatch childFetched;
        FakeFetcher() { super(1000, false); }
        @Override public Response request(String url, String method, boolean body) {
            Response response = new Response(); response.status = 200; response.finalUrl = url; response.contentType = "text/html";
            String html = "<p>正文错词</p>";
            if (childFetched != null) {
                if (url.endsWith("/child")) { childFetched.countDown(); html = "<p>子页正文</p>"; }
                else html = "<a href='/child'>子页</a><p>首页正文</p>";
            }
            response.charset = "UTF-8"; response.body = html.getBytes(StandardCharsets.UTF_8); return response;
        }
    }
}
