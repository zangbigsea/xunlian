package io.github.xunlian.crawler;

import static org.junit.Assert.*;

import com.sun.net.httpserver.HttpServer;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.model.LinkRecord;

import org.junit.*;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 使用本地 HTTP 服务及可选无头 Firefox 142，验证首次加载、XHR、POST 与加载更多请求均被采集且不重复发送。
 *
 * @author zanghaibin
 */
public class BrowserNetworkIntegrationTest {
    @Test
    public void capturesRealBrowserRequestsWithoutReplayingPost() throws Exception {
        String driver = System.getenv("XUNLIAN_TEST_GECKODRIVER");
        if (driver == null || driver.isBlank())
            driver = System.getenv("LINKCHECKER_TEST_GECKODRIVER");
        Assume.assumeTrue(
                "设置 XUNLIAN_TEST_GECKODRIVER 可启用本地 Firefox 142 验证",
                driver != null && !driver.isBlank());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger posts = new AtomicInteger(), getSubmit = new AtomicInteger();
        server.createContext(
                "/",
                exchange -> {
                    String path = exchange.getRequestURI().getPath();
                    String body = "{}";
                    int code = 200;
                    String type = "application/json";
                    if (path.equals("/")) {
                        type = "text/html";
                        body =
                                "<html><body><h1>Local interface scan fixture</h1>"
                                    + "<div class='tab-wrapper'><span class='active'>省内动态</span></div><button"
                                    + " onclick=\"fetch('/next').then(()=>{var hidden=document.createElement('input');hidden.type='hidden';hidden.value=['139','0013','9000'].join('');document.body.appendChild(hidden);this.remove();var"
                                    + " a=document.createElement('a');a.href='/article';a.textContent='article';document.body.appendChild(a);})\">加载更多</button><script>fetch('/ok');fetch('/submit',{method:'POST',body:'do-not-store'});var"
                                    + " x=new"
                                    + " XMLHttpRequest();x.open('GET','/missing');x.send();</script></body></html>";
                    } else if (path.equals("/missing") || path.equals("/article")) code = 404;
                    else if (path.equals("/next")) code = 500;
                    else if (path.equals("/submit")) {
                        if (exchange.getRequestMethod().equals("POST")) {
                            body = "{\"phone\":\"13600136000\"}";
                            posts.incrementAndGet();
                            code = 201;
                        } else {
                            getSubmit.incrementAndGet();
                            code = 405;
                        }
                    }
                    exchange.getRequestBody().readAllBytes();
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", type + "; charset=UTF-8");
                    exchange.sendResponseHeaders(code, bytes.length);
                    exchange.getResponseBody().write(bytes);
                    exchange.close();
                });
        server.start();
        var config = new CrawlConfig();
        config.startUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        config.geckoDriverPath = driver;
        config.renderMode = CrawlConfig.RenderMode.ALL;
        config.maxDepth = 1;
        config.delayMs = 0;
        config.renderWaitMs = 4000;
        config.maxPaginationClicks = 2;
        CountDownLatch done = new CountDownLatch(1);
        StringBuilder logs = new StringBuilder();
        var crawler =
                new Crawler(
                        config,
                        new Crawler.Listener() {
                            public void onIssue(LinkRecord r) {}

                            public synchronized void onLog(String message) {
                                logs.append(message).append('\n');
                            }

                            public void onFinished(boolean stopped) {
                                done.countDown();
                            }
                        });
        try {
            crawler.start();
            assertTrue(logs.toString(), done.await(45, TimeUnit.SECONDS));
            var requests = crawler.getAllRecords().stream().filter(r -> r.browserNetwork).toList();
            assertTrue(
                    logs.toString(),
                    requests.stream().anyMatch(r -> r.url.endsWith("/ok") && r.status == 200));
            assertTrue(
                    requests.toString(),
                    requests.stream()
                            .anyMatch(
                                    r ->
                                            r.url.endsWith("/submit")
                                                    && r.requestMethod.equals("POST")
                                                    && r.status == 201));
            assertTrue(
                    requests.stream()
                            .anyMatch(
                                    r ->
                                            r.url.endsWith("/missing")
                                                    && r.requestType.equals("XHR")
                                                    && r.level == LinkRecord.Level.BROKEN));
            assertTrue(
                    logs.toString(),
                    requests.stream().anyMatch(r -> r.url.endsWith("/next") && r.status == 500));
            var page = crawler.getAllRecords().stream().filter(r -> r.url.equals(config.startUrl) && !r.browserNetwork).findFirst().orElseThrow();
            assertTrue(page.contentDetails(), page.contentDetails().contains("139****9000"));
            assertTrue(page.contentDetails().contains("动态 DOM"));
            assertEquals(LinkRecord.Level.OK, page.linkLevel());
            assertEquals(200, page.status);
            var article = crawler.getAllRecords().stream()
                    .filter(r -> !r.browserNetwork && r.url.endsWith("/article")).findFirst().orElseThrow();
            assertEquals(LinkRecord.Level.BROKEN, article.level);
            assertEquals(1, article.refCount.get());
            assertEquals("栏目 1「省内动态」，第 2 页（在该栏目翻页 1 次后发现）",
                    article.sourceLocations.get(config.startUrl));
            var post = requests.stream().filter(r -> r.url.endsWith("/submit") && r.requestMethod.equals("POST")).findFirst().orElseThrow();
            assertTrue(post.contentDetails(), post.contentDetails().contains("136****6000"));
            assertEquals(LinkRecord.Level.OK, post.linkLevel());
            assertEquals(1, posts.get());
            assertEquals(0, getSubmit.get());
            assertTrue(requests.stream().allMatch(r -> r.sources.contains(config.startUrl)));
        } finally {
            crawler.stop();
            server.stop(0);
        }
    }
}
