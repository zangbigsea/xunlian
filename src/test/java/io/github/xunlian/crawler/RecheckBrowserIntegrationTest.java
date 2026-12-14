package io.github.xunlian.crawler;

import static org.junit.Assert.*;
import com.sun.net.httpserver.HttpServer;
import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.storage.ScanHistoryStore;
import io.github.xunlian.util.UrlUtil;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;

/**
 * 使用真实 Firefox 142 验证异常接口只通过来源页自然触发，完成后停止翻页且不跟进其他链接。
 *
 * @author zanghaibin
 */
public class RecheckBrowserIntegrationTest {
    @Test public void finishesAfterObservedPostWithoutFollowingLinksOrClickingMore() throws Exception {
        String driver = System.getenv("XUNLIAN_TEST_GECKODRIVER");
        if (driver == null || driver.isBlank()) driver = System.getenv("LINKCHECKER_TEST_GECKODRIVER");
        Assume.assumeTrue(driver != null && !driver.isBlank());
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger posts = new AtomicInteger(), apiGets = new AtomicInteger(), more = new AtomicInteger(), unrelated = new AtomicInteger();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = "{\"ok\":true}";
            String type = "application/json";
            if (path.equals("/")) {
                type = "text/html";
                body = "<html><body>recheck fixture<a href='/unrelated'>unrelated</a>"
                        + "<button onclick=\"fetch('/more',{method:'POST'})\">加载更多</button>"
                        + "<script>fetch('/api',{method:'POST',body:'current-page-request'});</script></body></html>";
            } else if (path.equals("/api")) {
                if (exchange.getRequestMethod().equals("POST")) posts.incrementAndGet();
                else apiGets.incrementAndGet();
            } else if (path.equals("/more")) more.incrementAndGet();
            else if (path.equals("/unrelated")) unrelated.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", type + ";charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String root = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        var summary = new Crawler.Summary();
        summary.site = UrlUtil.hostOf(root);
        summary.startUrl = root;
        summary.config = new CrawlConfig();
        summary.config.startUrl = root;
        summary.config.geckoDriverPath = driver;
        summary.config.delayMs = 0;
        summary.config.renderWaitMs = 3500;
        summary.config.maxPaginationClicks = 10;
        summary.config.browserCount = 1;
        var original = new LinkRecord(summary.site, root + "api", true);
        original.level = LinkRecord.Level.BROKEN;
        original.status = 500;
        original.browserNetwork = true;
        original.requestType = "Fetch";
        original.requestMethod = "POST";
        original.addSource(root);
        var plan = RecheckPlan.create(new ScanHistoryStore.Snapshot(List.of(summary), List.of(original)),
                "parent", "original", true, true, true, false).sites.get(0);
        CountDownLatch done = new CountDownLatch(1);
        var crawler = new Crawler(plan.config, new Crawler.Listener() {
            public void onLog(String message) {}
            public void onIssue(LinkRecord record) {}
            public void onFinished(boolean stopped) { done.countDown(); }
        }, plan);
        try {
            crawler.start();
            assertTrue(done.await(30, TimeUnit.SECONDS));
            assertEquals(1, posts.get());
            assertEquals(0, apiGets.get());
            assertEquals(0, more.get());
            assertEquals(0, unrelated.get());
            assertEquals(1, crawler.summary().recheckRecovered);
            assertEquals(0, crawler.summary().recheckUnverified);
            assertEquals(2, crawler.getAllRecords().size());
            assertEquals(500, original.status);
        } finally { crawler.stop(); server.stop(0); }
    }
}
