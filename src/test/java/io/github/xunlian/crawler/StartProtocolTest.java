package io.github.xunlian.crawler;

import static org.junit.Assert.*;

import io.github.xunlian.browser.BrowserPool;
import io.github.xunlian.browser.BrowserReview;
import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.http.HttpFetcher;
import io.github.xunlian.http.StartProtocolResolver;
import io.github.xunlian.http.*;
import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.schedule.ScheduledTask;
import io.github.xunlian.storage.ScheduleStore;
import io.github.xunlian.util.UrlUtil;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.SSLHandshakeException;

/**
 * 验证裸地址自动选择协议、显式 HTTPS 保持不变和定时任务的输入语义持久化。
 *
 * @author zanghaibin
 */
public class StartProtocolTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));

    @Test
    public void preservesAutomaticAndExplicitInputAcrossConfigCopies() {
        assertEquals("example.test/", UrlUtil.normalizeInput("EXAMPLE.test"));
        assertEquals("https://example.test/", UrlUtil.normalizeInput("https://EXAMPLE.test"));
        assertEquals("http://example.test/", UrlUtil.normalizeInput("http://example.test"));
        assertEquals("example.test", UrlUtil.hostOf("example.test/"));
        CrawlConfig base = new CrawlConfig();
        CrawlConfig auto = base.copyForSite("example.test/");
        assertTrue(auto.autoProtocol);
        assertTrue(auto.copyForSite(auto.startUrl).autoProtocol);
        assertFalse(base.copyForSite("https://example.test/").autoProtocol);
    }

    @Test
    public void bareAddressUsesHttpAfterSniRejectionWithoutFetchingHomepageTwice()
            throws Exception {
        FakeFetcher fetcher = new FakeFetcher();
        Crawler crawler = run("example.test/", fetcher);
        assertEquals("http://example.test/", crawler.summary().startUrl);
        assertTrue(crawler.summary().protocolSelection.contains("已自动选择"));
        assertTrue(crawler.summary().config.autoProtocol);
        assertEquals(
                List.of(
                        "https://example.test/",
                        "http://example.test/",
                        "http://example.test/news"),
                fetcher.requests);
        assertTrue(crawler.getIssues().isEmpty());
        assertEquals(2, crawler.summary().checked);
        assertTrue(
                crawler.getAllRecords().stream()
                        .anyMatch(r -> r.url.equals("http://example.test/")));
    }

    @Test
    public void explicitHttpsNeverTriggersHttpFallback() throws Exception {
        FakeFetcher fetcher = new FakeFetcher();
        Crawler crawler = run("https://example.test/", fetcher);
        assertEquals(List.of("https://example.test/"), fetcher.requests);
        assertEquals(1, crawler.summary().broken);
        assertEquals(-1, crawler.getIssues().get(0).status);
        assertNull(crawler.summary().protocolSelection);
    }

    @Test
    public void interruptedHttpsEntryRetriesThenUsesFirefoxToContinueOrReportsIncomplete() throws Exception {
        for (String outcome : List.of("ready", "partial", "unavailable")) {
            String homepage = "https://example.test/";
            String article = homepage + "article";
            List<String> requests = new CopyOnWriteArrayList<>();
            List<String> reviews = new CopyOnWriteArrayList<>();
            HttpFetcher fetcher = new HttpFetcher(1000, false) {
                @Override
                protected java.net.HttpURLConnection open(String url, String method) throws java.io.IOException {
                    throw new SSLHandshakeException("Remote host terminated the handshake");
                }

                @Override
                public Response request(String url, String method, boolean body) {
                    requests.add(url);
                    if (!article.equals(url)) return super.request(url, method, body);
                    Response result = new Response();
                    result.status = 204;
                    result.finalUrl = url;
                    return result;
                }
            };
            CrawlConfig cfg = new CrawlConfig();
            cfg.startUrl = homepage;
            cfg.maxDepth = 1;
            cfg.delayMs = 0;
            cfg.checkSensitiveContent = false;
            var browser = new BrowserPool(cfg, message -> {}) {
                @Override
                public BrowserReview review(String url) {
                    reviews.add(url);
                    return switch (outcome) {
                        case "ready" -> new BrowserReview(200, url, "首页",
                                "<a href='/article'>文章</a>", true, "浏览器可访问");
                        case "partial" -> new BrowserReview(200, url, "首页",
                                "<a href='/article'>文章</a>", false, "页面加载未确认完整");
                        default -> BrowserReview.unavailable("浏览器 HTTPS 握手失败");
                    };
                }
            };
            CountDownLatch finished = new CountDownLatch(1);
            Crawler crawler = new Crawler(cfg, new Crawler.Listener() {
                public void onIssue(LinkRecord record) {}
                public void onLog(String message) {}
                public void onFinished(boolean stopped) { finished.countDown(); }
            }, fetcher, browser);
            crawler.start();
            try {
                assertTrue(finished.await(8, TimeUnit.SECONDS));
                assertEquals(List.of(homepage), reviews);
                assertEquals(0, crawler.summary().broken);
                if (outcome.equals("unavailable")) {
                    assertEquals(List.of(homepage, homepage), requests);
                    assertEquals(0, crawler.summary().pagesParsed);
                    assertTrue(crawler.summary().renderFailures.get(homepage).contains("站点扫描未展开"));
                } else {
                    assertEquals(List.of(homepage, homepage, article), requests);
                    assertEquals(1, crawler.summary().pagesParsed);
                    if (outcome.equals("ready")) assertTrue(crawler.summary().renderFailures.isEmpty());
                    else assertTrue(crawler.summary().renderFailures.get(homepage).contains("已提取可用链接"));
                }
            } finally {
                crawler.stop();
            }
        }
    }

    @Test
    public void ordinaryHttpErrorsAndCertificateErrorsDoNotTriggerFallback() {
        for (boolean certificateError : new boolean[] {false, true}) {
            List<String> calls = new ArrayList<>();
            HttpFetcher fetcher =
                    new HttpFetcher(1000, false) {
                        @Override
                        public Response request(String url, String method, boolean body) {
                            calls.add(url);
                            Response response = new Response();
                            response.finalUrl = url;
                            response.status = certificateError ? -1 : 403;
                            if (certificateError) response.error = "PKIX path building failed";
                            return response;
                        }
                    };
            var result = StartProtocolResolver.resolve("https://example.test/", fetcher);
            assertEquals("https://example.test/", result.url());
            assertEquals(List.of("https://example.test/"), calls);
        }
    }

    @Test
    public void unsuccessfulHttpProbePreservesOriginalHttpsFailure() {
        HttpFetcher fetcher =
                new HttpFetcher(1000, false) {
                    @Override
                    public Response request(String url, String method, boolean body) {
                        Response response = new Response();
                        response.finalUrl = url;
                        response.sniRejected = url.startsWith("https:");
                        response.error =
                                response.sniRejected ? "unrecognized_name" : "Connection refused";
                        return response;
                    }
                };
        var result = StartProtocolResolver.resolve("https://example.test/", fetcher);
        assertEquals("https://example.test/", result.url());
        assertEquals("unrecognized_name", result.response().error);
        assertTrue(result.detail().contains("Connection refused"));
    }

    @Test
    public void scheduledTasksPreserveBareAddressOnDisk() throws Exception {
        var store = new ScheduleStore(folder.getRoot().toPath().resolve("schedule.properties"));
        var task = ScheduledTask.create("自动协议", List.of("example.test/"), Instant.now(), 0);
        store.save(List.of(task));
        assertEquals("example.test/", store.load().get(0).urls().get(0));
        assertTrue(new CrawlConfig().copyForSite(store.load().get(0).urls().get(0)).autoProtocol);
    }

    private Crawler run(String input, FakeFetcher fetcher) throws Exception {
        CrawlConfig cfg = new CrawlConfig();
        cfg.startUrl = input;
        cfg.renderMode = CrawlConfig.RenderMode.OFF;
        cfg.threads = 1;
        cfg.delayMs = 0;
        cfg.maxDepth = 1;
        CountDownLatch finished = new CountDownLatch(1);
        Crawler crawler =
                new Crawler(
                        cfg,
                        new Crawler.Listener() {
                            public void onIssue(LinkRecord record) {}

                            public void onLog(String message) {}

                            public void onFinished(boolean stopped) {
                                finished.countDown();
                            }
                        },
                        fetcher,
                        null);
        crawler.start();
        try {
            assertTrue(finished.await(5, TimeUnit.SECONDS));
        } finally {
            if (!crawler.summary().finished) crawler.stop();
        }
        return crawler;
    }

    /**
     * 模拟 HTTPS 的 SNI 拒绝与正常 HTTP 页面，并记录实际请求顺序。
     *
     * @author zanghaibin
     */
    private static class FakeFetcher extends HttpFetcher {
        final List<String> requests = new CopyOnWriteArrayList<>();

        FakeFetcher() {
            super(1000, false);
        }

        @Override
        public Response request(String url, String method, boolean body) {
            requests.add(url);
            Response response = new Response();
            response.finalUrl = url;
            if (url.startsWith("https:")) {
                response.error = "unrecognized_name";
                response.sniRejected = true;
            } else {
                response.status = 200;
                response.charset = "UTF-8";
                if (url.equals("http://example.test/"))
                    response.body = "<a href='/news'>新闻</a>".getBytes(StandardCharsets.UTF_8);
            }
            return response;
        }
    }
}
