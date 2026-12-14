package io.github.xunlian.crawler;

import static org.junit.Assert.*;

import io.github.xunlian.browser.BrowserNetworkRequest;
import io.github.xunlian.browser.BrowserPool;
import io.github.xunlian.browser.BrowserReview;
import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.http.AccessChallenge;
import io.github.xunlian.http.HttpFetcher;
import io.github.xunlian.model.LinkRecord;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 使用可控的请求器和浏览器验证双队列并发、延迟发现链接和停止行为。
 *
 * @author zanghaibin
 */
public class CrawlerSchedulingTest {
    @Test
    public void incompleteRenderRetainsReasonWithoutInventingHttpFailure() throws Exception {
        Fixture f = new Fixture(false);
        f.browser.failure = "Chrome 会话已断开";
        try {
            f.crawler.start();
            assertTrue(f.browser.started.await(5, TimeUnit.SECONDS));
            f.browser.release.countDown();
            assertTrue(f.finished.await(5, TimeUnit.SECONDS));
            assertEquals(1, f.crawler.summary().renderRequested);
            assertEquals(0, f.crawler.summary().renderedPages);
            assertEquals(
                    "Chrome 会话已断开", f.crawler.summary().renderFailures.get("http://example.test/"));
            assertEquals(0, f.crawler.summary().broken);
            assertEquals(101, f.crawler.summary().checked);
        } finally {
            f.crawler.stop();
        }
    }

    @Test
    public void httpContinuesWhileRenderingAndWaitsForLateLinks() throws Exception {
        Fixture f = new Fixture(false);
        try {
            f.crawler.start();
            assertTrue(f.browser.started.await(5, TimeUnit.SECONDS));
            assertTrue("一个 HTTP 线程也应在浏览器阻塞时完成全部静态链接", f.checked.await(5, TimeUnit.SECONDS));
            assertEquals(101, f.crawler.summary().checked);
            assertEquals(0, f.crawler.summary().renderedPages);
            assertEquals(1, f.crawler.summary().browserActive);
            assertFalse(f.crawler.summary().finished);
            f.browser.release.countDown();
            assertTrue(f.finished.await(5, TimeUnit.SECONDS));
            assertEquals(102, f.crawler.summary().checked);
            assertEquals(1, f.crawler.summary().renderedPages);
            assertEquals(0, f.crawler.summary().pending);
            assertEquals(1, f.finishCalls.get());
        } finally {
            f.crawler.stop();
        }
    }

    @Test
    public void review412DoesNotBlockHttpAndKeepsOriginalStatus() throws Exception {
        Fixture f = new Fixture(true);
        try {
            f.crawler.start();
            assertTrue(f.browser.started.await(5, TimeUnit.SECONDS));
            assertTrue(f.checked.await(5, TimeUnit.SECONDS));
            assertEquals(102, f.crawler.summary().checked);
            assertFalse(f.crawler.summary().finished);
            f.browser.release.countDown();
            assertTrue(f.finished.await(5, TimeUnit.SECONDS));
            assertTrue(f.crawler.getIssues().isEmpty());
            LinkRecord issue = f.crawler.getAllRecords().stream().filter(r -> r.status == 412).findFirst().orElseThrow();
            assertEquals(LinkRecord.Level.OK, issue.level);
            assertEquals(412, issue.status);
            assertEquals(200, issue.browserStatus);
            assertEquals(0, f.crawler.summary().warn);
            assertEquals(1, f.finishCalls.get());
        } finally {
            f.crawler.stop();
        }
    }

    @Test
    public void external500RetainsHttpEvidenceAndUsesConfirmedBrowserResult() throws Exception {
        assertExternalReview(500, null, LinkRecord.Level.BROKEN, 0);
    }

    @Test
    public void retriesUncertainHttpResultsBeforeBrowserReview() throws Exception {
        assertExternalReview(503, null, LinkRecord.Level.BROKEN, 2);
        assertExternalReview(429, null, LinkRecord.Level.WARN, 2);
        assertExternalReview(-1, null, LinkRecord.Level.WARN, 1);
    }

    @Test
    public void external403WithoutChallengeRequiresPositiveBrowserEvidence() throws Exception {
        assertExternalReview(403, null, LinkRecord.Level.WARN, 0);
    }

    @Test
    public void edgeOne567AndCookieChallenge521RequirePositiveBrowserEvidence() throws Exception {
        assertExternalReview(567, "腾讯云 EdgeOne 拒绝了扫描请求", LinkRecord.Level.WARN, 0);
        assertExternalReview(521, "返回 Cookie / JavaScript 验证页", LinkRecord.Level.WARN, 0);
    }

    @Test
    public void externalHttpFailuresCanRecoverViaBrowserHttpsUpgradeWithoutRecordingExternalSubrequests()
            throws Exception {
        CrawlConfig config = new CrawlConfig();
        config.startUrl = "http://example.test/";
        config.threads = 2;
        config.browserCount = 1;
        config.maxDepth = 1;
        config.delayMs = 0;
        config.renderMode = CrawlConfig.RenderMode.AUTO;
        CountDownLatch finished = new CountDownLatch(1);
        HttpFetcher fetcher =
                new HttpFetcher(1000, false) {
                    @Override
                    public Response request(String url, String method, boolean body) {
                        Response r = new Response();
                        r.contentType = "text/html";
                        r.charset = "UTF-8";
                        r.finalUrl = url;
                        if (url.equals("http://example.test/")) {
                            r.status = 200;
                            String html =
                                    "<html><body>静态测试首页，避免触发空挂载点动态渲染。"
                                            + "<a href='http://xyhn.example.org/'>海南门户</a>"
                                            + "<a href='http://qhcredit.example.org/'>青海门户</a>"
                                            + "<a href='http://dead.example.org/missing'>双协议失效</a>"
                                            + "<a href='https://already-https.example.org/missing'>HTTPS失效</a>"
                                            + "</body></html>";
                            r.body = html.getBytes(StandardCharsets.UTF_8);
                        } else if (url.equals("http://qhcredit.example.org/")) {
                            r.status = 503;
                            r.retryAfter = "0";
                        } else {
                            r.status = 404;
                        }
                        return r;
                    }
                };
        BrowserPool browser =
                new BrowserPool(config, msg -> {}) {
                    @Override
                    public BrowserReview review(String url) {
                        if (url.equals("https://already-https.example.org/missing")) {
                            throw new AssertionError("已经是 HTTPS 的普通 404 不应触发浏览器复核");
                        }
                        if (url.equals("http://dead.example.org/missing")) {
                            return new BrowserReview(
                                    404, url, "404", "<body>未找到</body>", false, "浏览器主文档返回 HTTP 404，需人工确认");
                        }
                        String https = "https://" + url.substring("http://".length());
                        var externalSubrequest =
                                new BrowserNetworkRequest(
                                        https + "api/pending",
                                        "POST",
                                        "XHR",
                                        https,
                                        -1,
                                        null,
                                        false,
                                        null);
                        return new BrowserReview(
                                200,
                                https,
                                "正常门户",
                                "<body>正常门户</body>",
                                true,
                                "浏览器通过 HTTPS 自动升级可访问（主文档 HTTP 200，页面已加载）",
                                java.util.List.of(externalSubrequest),
                                true);
                    }
                };
        Crawler crawler =
                new Crawler(
                        config,
                        new Crawler.Listener() {
                            @Override
                            public void onIssue(LinkRecord rec) {}

                            @Override
                            public void onLog(String msg) {}

                            @Override
                            public void onFinished(boolean stopped) {
                                finished.countDown();
                            }
                        },
                        fetcher,
                        browser);
        try {
            crawler.start();
            assertTrue(finished.await(5, TimeUnit.SECONDS));
            LinkRecord hainan =
                    crawler.getAllRecords().stream()
                            .filter(r -> r.url.equals("http://xyhn.example.org/"))
                            .findFirst()
                            .orElseThrow();
            assertEquals(404, hainan.status);
            assertEquals(200, hainan.browserStatus);
            assertEquals("https://xyhn.example.org/", hainan.browserFinalUrl);
            assertEquals(LinkRecord.Level.OK, hainan.level);

            LinkRecord qinghai =
                    crawler.getAllRecords().stream()
                            .filter(r -> r.url.equals("http://qhcredit.example.org/"))
                            .findFirst()
                            .orElseThrow();
            assertEquals(503, qinghai.status);
            assertEquals(200, qinghai.browserStatus);
            assertEquals("https://qhcredit.example.org/", qinghai.browserFinalUrl);
            assertEquals(LinkRecord.Level.OK, qinghai.level);

            assertEquals(2, crawler.summary().broken);
            assertEquals(0, crawler.summary().warn);
            assertTrue(crawler.summary().renderFailures.isEmpty());
            assertTrue(crawler.getAllRecords().stream().noneMatch(r -> r.browserNetwork));
        } finally {
            crawler.stop();
        }
    }

    private void assertExternalReview(int status, String accessRestriction, LinkRecord.Level originalLevel,
            int retries) throws Exception {
        for (boolean accessible : new boolean[] {true, false}) {
            Fixture f = new Fixture(true, status);
            f.browser.reviewAccessible = accessible;
            try {
                f.crawler.start();
                assertTrue(f.browser.started.await(5, TimeUnit.SECONDS));
                assertEquals(retries, f.crawler.summary().retries);
                f.browser.release.countDown();
                assertTrue(f.finished.await(5, TimeUnit.SECONDS));
                LinkRecord result = f.crawler.getAllRecords().stream()
                        .filter(r -> r.url.equals("https://external.test/protected"))
                        .findFirst().orElseThrow();
                assertEquals(status, result.status);
                if (status == 403) assertEquals("403 Forbidden", result.responseSnippet);
                if (status == -1) {
                    assertEquals("连接/读取超时", result.httpFailure);
                    assertTrue(result.error.contains("原始请求未取得 HTTP 响应；连接/读取超时"));
                }
                assertEquals(accessRestriction, result.accessRestriction);
                assertEquals(accessible ? 200 : status, result.browserStatus);
                assertEquals(accessible ? LinkRecord.Level.OK : originalLevel, result.level);
                assertEquals(!accessible && originalLevel == LinkRecord.Level.WARN ? 1 : 0, f.crawler.summary().warn);
                assertEquals(!accessible && originalLevel == LinkRecord.Level.BROKEN ? 1 : 0, f.crawler.summary().broken);
                assertEquals(!accessible, f.crawler.getIssues().contains(result));
            } finally {
                f.crawler.stop();
            }
        }
    }

    @Test
    public void stopInterruptsBrowserAndFinishesOnce() throws Exception {
        Fixture f = new Fixture(false);
        f.crawler.start();
        assertTrue(f.browser.started.await(5, TimeUnit.SECONDS));
        f.crawler.stop();
        assertTrue(f.finished.await(5, TimeUnit.SECONDS));
        assertTrue(f.browser.interrupted.await(5, TimeUnit.SECONDS));
        assertTrue(f.crawler.summary().stopped);
        assertEquals(0, f.crawler.summary().browserQueued);
        assertEquals(1, f.finishCalls.get());
    }

    /**
     * 为每个调度场景提供独立配置、回调和同步信号。
     *
     * @author zanghaibin
     */
    private static class Fixture {
        final CountDownLatch checked;
        final CountDownLatch finished = new CountDownLatch(1);
        final AtomicInteger finishCalls = new AtomicInteger();
        final BlockingBrowser browser;
        final Crawler crawler;

        Fixture(boolean review) {
            this(review, 412);
        }

        Fixture(boolean review, int reviewStatus) {
            CrawlConfig config = new CrawlConfig();
            config.startUrl = "http://example.test/";
            config.threads = 1;
            config.browserCount = 1;
            config.maxDepth = 1;
            config.delayMs = 0;
            config.renderMode = review ? CrawlConfig.RenderMode.AUTO : CrawlConfig.RenderMode.ALL;
            checked = new CountDownLatch(review ? 102 : 101);
            browser = new BlockingBrowser(config);
            browser.deniedStatus = reviewStatus;
            crawler =
                    new Crawler(
                            config,
                            new Crawler.Listener() {
                                @Override
                                public void onChecked(LinkRecord record) {
                                    checked.countDown();
                                }

                                @Override
                                public void onIssue(LinkRecord record) {}

                                @Override
                                public void onLog(String message) {}

                                @Override
                                public void onFinished(boolean stopped) {
                                    finishCalls.incrementAndGet();
                                    finished.countDown();
                                }
                            },
                            new FakeFetcher(review, reviewStatus),
                            browser);
        }
    }

    /**
     * 模拟一个包含一百个链接的站点，无外部网络依赖。
     *
     * @author zanghaibin
     */
    private static class FakeFetcher extends HttpFetcher {
        private final boolean review;
        private final int reviewStatus;

        FakeFetcher(boolean review, int reviewStatus) {
            super(1000, false);
            this.review = review;
            this.reviewStatus = reviewStatus;
        }

        @Override
        public Response request(String url, String method, boolean body) {
            Response response = new Response();
            response.status = url.endsWith("protected") ? reviewStatus : 200;
            response.contentType = "text/html";
            response.finalUrl = url;
            response.charset = "UTF-8";
            if (response.status == 503 || response.status == 429) response.retryAfter = "0";
            if (response.status == -1) {
                response.error = "连接/读取超时";
                response.retryable = true;
            }
            if (response.status == 403 && method.equals("GET")) response.responseSnippet = "403 Forbidden";
            if (response.status == 567) response.accessRestriction = AccessChallenge.detect(567, null, "TencentEdgeOne");
            if (response.status == 521) response.accessRestriction = AccessChallenge.detect(521,
                    "<script>document.cookie='test'; location.reload()</script>");
            if (url.equals("http://example.test/")) {
                StringBuilder html =
                        new StringBuilder("<html><body>本地测试网站链接列表，确保存在充足的静态内容，不触发空挂载点检测。");
                if (review) {
                    String target = reviewStatus == 412 ? "/protected" : "https://external.test/protected";
                    html.append("<a href='").append(target).append("'>需复核</a>");
                }
                for (int i = 0; i < 100; i++)
                    html.append("<a href='/page/").append(i).append("'>页面</a>");
                response.body =
                        html.append("</body></html>").toString().getBytes(StandardCharsets.UTF_8);
            }
            return response;
        }
    }

    /**
     * 在浏览器任务处阻塞，以验证 HTTP 队列可独立前进。
     *
     * @author zanghaibin
     */
    private static class BlockingBrowser extends BrowserPool {
        volatile String failure;
        boolean reviewAccessible = true;
        int deniedStatus;
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch interrupted = new CountDownLatch(1);

        BlockingBrowser(CrawlConfig config) {
            super(config, message -> {});
        }

        private void waitForRelease() throws InterruptedException {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException ex) {
                interrupted.countDown();
                throw ex;
            }
        }

        @Override
        public RenderResult renderAndExtract(String url, Consumer<String> onLink)
                throws InterruptedException {
            waitForRelease();
            if (failure != null) {
                RenderResult result = new RenderResult();
                result.failureReason = failure;
                return result;
            }
            onLink.accept("http://example.test/late");
            RenderResult result = new RenderResult();
            result.completed = true;
            return result;
        }

        @Override
        public BrowserReview review(String url) throws InterruptedException {
            waitForRelease();
            if (!reviewAccessible)
                return new BrowserReview(deniedStatus, url, "错误页面", "<body>错误页面</body>", false,
                        deniedStatus > 0 ? "浏览器仍返回 HTTP " + deniedStatus : "浏览器导航超时");
            return new BrowserReview(200, url, "正常页面", "<body>正常页面</body>", true, "浏览器可访问");
        }
    }
}
