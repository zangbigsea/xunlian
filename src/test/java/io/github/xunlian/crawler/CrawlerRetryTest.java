package io.github.xunlian.crawler;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.http.HttpFetcher;
import io.github.xunlian.model.LinkRecord;
import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 验证单线程限流重试不阻塞其他链接、延迟任务停止与 Retry-After 边界。
 *
 * @author zanghaibin
 */
public class CrawlerRetryTest {
    @Test public void singleWorkerContinuesAndWaitsForRetry() throws Exception {
        Fixture f = new Fixture();
        try {
            f.crawler.start();
            assertTrue(f.fast.await(1500, TimeUnit.MILLISECONDS));
            assertFalse(f.crawler.summary().finished);
            assertEquals(1, f.crawler.summary().retryQueued);
            assertTrue(f.finished.await(6, TimeUnit.SECONDS));
            assertEquals(2, f.fetcher.attempts.get());
            assertEquals(3, f.crawler.summary().checked);
            assertEquals(0, f.crawler.summary().pending);
            assertEquals(1, f.finishCalls.get());
            assertEquals(1, f.crawler.summary().retries);
            assertTrue(f.crawler.summary().retryWaitMs >= 1900);
        } finally { f.crawler.stop(); }
    }
    @Test public void stopCancelsDelayedRetry() throws Exception {
        Fixture f = new Fixture();
        try {
            f.crawler.start();
            assertTrue(f.fast.await(1500, TimeUnit.MILLISECONDS));
            f.crawler.stop();
            assertTrue(f.finished.await(1, TimeUnit.SECONDS));
            Thread.sleep(2300);
            assertEquals(1, f.fetcher.attempts.get());
            assertEquals(0, f.crawler.summary().retryQueued);
            assertEquals(1, f.finishCalls.get());
        } finally { f.crawler.stop(); }
    }
    @Test public void retryAfterHandlesDatesAndInvalidValues() {
        HttpFetcher.Response r = new HttpFetcher.Response();
        r.retryAfter = "-10"; assertEquals(0, Crawler.retryDelay(r, 0));
        r.retryAfter = "9999999999"; assertEquals(30000, Crawler.retryDelay(r, 0));
        r.retryAfter = "invalid"; assertEquals(4000, Crawler.retryDelay(r, 1));
        r.retryAfter = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(10)
                .format(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME);
        long delay = Crawler.retryDelay(r, 0);
        assertTrue(delay > 8000 && delay <= 10000);
        r.retryAfter = "Wed, 21 Oct 2015 07:28:00 GMT";
        assertEquals(0, Crawler.retryDelay(r, 0));
    }
    /**
     * 提供一个限流链接和一个正常链接的独立扫描环境。
     * @author zanghaibin
     */
    private static class Fixture {
        final CountDownLatch fast = new CountDownLatch(1), finished = new CountDownLatch(1);
        final AtomicInteger finishCalls = new AtomicInteger();
        final Fetcher fetcher = new Fetcher();
        final Crawler crawler;
        Fixture() {
            CrawlConfig c = new CrawlConfig();
            c.startUrl = "http://example.test/"; c.threads = 1; c.delayMs = 0;
            c.renderMode = CrawlConfig.RenderMode.OFF;
            crawler = new Crawler(c, new Crawler.Listener() {
                public void onChecked(LinkRecord r) { if (r.url.endsWith("/fast")) fast.countDown(); }
                public void onIssue(LinkRecord r) {}
                public void onLog(String s) {}
                public void onFinished(boolean stopped) { finishCalls.incrementAndGet(); finished.countDown(); }
            }, fetcher, null);
        }
    }
    /**
     * 无网络模拟一次限流及随后恢复的 HTTP 服务。
     * @author zanghaibin
     */
    private static class Fetcher extends HttpFetcher {
        final AtomicInteger attempts = new AtomicInteger();
        Fetcher() { super(1000, false); }
        @Override public Response request(String url, String method, boolean body) {
            Response r = new Response(); r.status = 200; r.finalUrl = url;
            r.contentType = "text/html"; r.charset = "UTF-8";
            String html = url.endsWith("/") ? "<a href='/slow'>slow</a><a href='/fast'>fast</a>" : "ok";
            r.body = html.getBytes(StandardCharsets.UTF_8);
            if (url.endsWith("/slow") && attempts.incrementAndGet() == 1) {
                r.status = 429; r.retryAfter = "2";
            }
            return r;
        }
    }
}
