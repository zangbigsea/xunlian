package io.github.xunlian.browser;

import static org.junit.Assert.*;
import com.sun.net.httpserver.HttpServer;
import io.github.xunlian.config.CrawlConfig;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.openqa.selenium.PageLoadStrategy;
import org.openqa.selenium.firefox.*;

/**
 * 使用本地慢资源与延迟 AJAX 验证提速、load 初始化保护、正文检测及导航超时后的实例复用。
 *
 * @author zanghaibin
 */
public class BrowserEfficiencyTest {
    private HttpServer server;
    private ExecutorService executor;
    private String root;
    private CrawlConfig config;
    private final List<String> logs = new CopyOnWriteArrayList<>();
    private final AtomicInteger apiRequests = new AtomicInteger();

    @Before public void setup() throws Exception {
        String driver = System.getenv("XUNLIAN_TEST_GECKODRIVER");
        if (driver == null || driver.isBlank()) driver = System.getenv("LINKCHECKER_TEST_GECKODRIVER");
        Assume.assumeTrue("需要本地 FirefoxDriver", driver != null && !driver.isBlank());
        config = new CrawlConfig();
        config.geckoDriverPath = driver;
        config.browserCount = 1;
        config.renderWaitMs = 3500;
        config.maxPaginationClicks = 1;
        config.delayMs = 0;
        executor = Executors.newCachedThreadPool();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String text;
            String type = "text/html; charset=UTF-8";
            try {
                if (path.equals("/slow-image")) {
                    Thread.sleep(6000);
                    type = "image/png";
                    text = "not-an-image";
                } else if (path.equals("/async-init")) {
                    Thread.sleep(1000);
                    type = "text/javascript";
                    text = "fetch('/api');document.body.insertAdjacentHTML('beforeend','<a href=\"/after-async\">late</a>');";
                } else if (path.equals("/async-page")) {
                    text = "<html><body>async fixture<img src='/slow-image'><script>"
                            + "var s=document.createElement('script');s.src='/async-init';document.head.appendChild(s);"
                            + "</script></body></html>";
                } else if (path.equals("/blocked-script")) {
                    Thread.sleep(20000);
                    type = "text/javascript";
                    text = "void 0;";
                } else if (path.equals("/api")) {
                    apiRequests.incrementAndGet();
                    type = "application/json";
                    byte[] body = "{\"phone\":\"13900139000\"}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", type);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().flush();
                    Thread.sleep(900); // Headers arrive first; the body must still be scanned.
                    exchange.getResponseBody().write(body);
                    exchange.close();
                    return;
                } else if (path.equals("/load-handler")) {
                    text = "<html><body>load fixture<img src='/slow-image'>"
                            + "<script>window.addEventListener('load',()=>{fetch('/api');"
                            + "document.body.insertAdjacentHTML('beforeend','<a href=\"/after-load\">late</a>');});</script></body></html>";
                } else if (path.equals("/timeout")) {
                    text = "<html><head><script defer src='/blocked-script'></script></head>"
                            + "<body><input hidden value='13800138000'><a href='/clean'>clean</a></body></html>";
                } else if (path.equals("/slow-page")) {
                    text = "<html><body>slow image fixture<img src='/slow-image'>"
                            + "<script>fetch('/api');</script><a href='/clean'>clean</a></body></html>";
                } else if (path.equals("/column")) {
                    text = """
                            <div id="tab-wrapper" class="tab-wrapper">
                              <span class="active">第一栏目</span><span>第二栏目</span>
                            </div>
                            <main class="news-list-container">
                              <div id="news-container"><a id="article" href="/article-one">第一篇</a></div>
                              <div id="pageNation"><button class="layui-laypage-next">下一页</button></div>
                            </main>
                            <footer></footer>
                            <script>
                              const next = document.querySelector('button');
                              const article = document.querySelector('#article');
                              next.onclick = () => {
                                article.href = '/article-two';
                                next.disabled = true;
                              };
                              const secondTab = document.querySelector('#tab-wrapper span:last-child');
                              secondTab.onclick = () => location.href = '/other';
                              secondTab.onmouseover = () => article.href = '/article-three';
                              setInterval(() => document.querySelector('footer').toggleAttribute('data-tick'), 100);
                            </script>
                            """;
                } else if (path.equals("/captcha-list")) {
                    text = """
                            <a href="/public-link">公开入口</a>
                            <div class="captcha-container"><input id="__captcha"></div>
                            <button class="layui-laypage-next" onclick="location.href='/other'">下一页</button>
                            """;
                } else text = "<html><body>clean fixture<a href='/other'>other</a></body></html>";
                byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", type);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            catch (java.io.IOException ignored) { /* Early navigation may cancel slow fixtures. */ }
            finally { exchange.close(); }
        });
        server.start();
        root = "http://127.0.0.1:" + server.getAddress().getPort();
        config.startUrl = root;
    }

    @After public void teardown() {
        if (server != null) server.stop(0);
        if (executor != null) executor.shutdownNow();
    }

    @Test public void returnsBeforeSlowImageWhileKeepingCompleteAjaxResponseInspection() throws Exception {
        long optimized;
        try (BrowserPool pool = new BrowserPool(config, logs::add)) {
            var result = pool.renderAndExtract(root + "/slow-page", link -> {});
            assertTrue(result.failureReason, result.completed);
            assertTrue(result.links.contains(root + "/clean"));
            assertTrue(result.networkRequests.toString(), result.networkRequests.stream().anyMatch(r ->
                    r.url().endsWith("/api") && r.completed() && r.contentScan() != null
                            && r.contentScan().details().contains("139****9000")));
            optimized = result.navigationMs + result.initialWaitMs;
        }
        assertEquals(1, apiRequests.get());
        FirefoxOptions options = new FirefoxOptions();
        options.addArguments("-headless");
        options.setBinary(BrowserRuntime.runtimeFile("xunlian.firefox", "browser/firefox142/core/firefox.exe").getAbsolutePath());
        options.setPageLoadStrategy(PageLoadStrategy.NORMAL);
        FirefoxDriver driver = new FirefoxDriver(new GeckoDriverService.Builder().usingDriverExecutable(new java.io.File(config.geckoDriverPath)).build(), options);
        long baseline;
        try {
            long began = System.nanoTime();
            driver.get(root + "/slow-page");
            baseline = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began);
        } finally { driver.quit(); }
        System.out.println("LOCAL_BENCHMARK normal_navigation_ms=" + baseline + " optimized_navigation_and_quiet_ms=" + optimized);
        assertTrue("normal=" + baseline + ", optimized=" + optimized, optimized + 1500 < baseline);
    }

    @Test public void preservesLoadEventInitializationAndLateAjaxBodies() throws Exception {
        config.renderWaitMs = 9000;
        try (BrowserPool pool = new BrowserPool(config, logs::add)) {
            var result = pool.renderAndExtract(root + "/load-handler", link -> {});
            assertTrue(result.failureReason, result.completed);
            assertTrue(result.links.toString(), result.links.contains(root + "/after-load"));
            assertTrue(result.networkRequests.stream().anyMatch(r -> r.url().endsWith("/api")
                    && r.contentScan() != null && r.contentScan().hasFindings()));
        }
        assertEquals(1, apiRequests.get());
    }

    @Test public void waitsForDynamicallyInsertedAsyncScriptsAndTheirAjax() throws Exception {
        try (BrowserPool pool = new BrowserPool(config, logs::add)) {
            var result = pool.renderAndExtract(root + "/async-page", link -> {});
            assertTrue(result.failureReason, result.completed);
            assertTrue(result.links.toString(), result.links.contains(root + "/after-async"));
            assertTrue(result.networkRequests.stream().anyMatch(r -> r.url().endsWith("/api")
                    && r.contentScan() != null && r.contentScan().hasFindings()));
        }
        assertEquals(1, apiRequests.get());
    }

    @Test public void collectsArticlesAcrossLayuiPagesAndHoverTabs() throws Exception {
        try (BrowserPool pool = new BrowserPool(config, logs::add)) {
            var result = pool.renderAndExtract(root + "/column", link -> {});
            assertTrue(result.failureReason, result.completed);
            assertEquals(1, result.pagesClicked);
            assertEquals(1, result.tabsSwitched);
            assertTrue(result.links.toString(), result.links.containsAll(List.of(
                    root + "/article-one", root + "/article-two", root + "/article-three")));
        }
    }

    @Test public void keepsPublicLinksAndStopsAtVisibleCaptcha() throws Exception {
        try (BrowserPool pool = new BrowserPool(config, logs::add)) {
            var result = pool.renderAndExtract(root + "/captcha-list", link -> {});
            assertFalse(result.completed);
            assertTrue(result.failureReason, result.failureReason.contains("验证码"));
            assertTrue(result.links.contains(root + "/public-link"));
            assertEquals(0, result.pagesClicked);
        }
    }

    @Test public void reusesLiveBrowserAfterNavigationTimeoutAndMarksPartialPage() throws Exception {
        config.timeoutMs = 1000; // Production timeout has a 15-second floor.
        config.renderWaitMs = 1000;
        try (BrowserPool pool = new BrowserPool(config, logs::add)) {
            var partial = pool.renderAndExtract(root + "/timeout", link -> {});
            assertFalse(partial.completed);
            assertTrue(partial.failureReason, partial.failureReason.contains("加载超时"));
            assertTrue(partial.contentScan.details(), partial.contentScan.hasFindings());
            var next = pool.renderAndExtract(root + "/clean", link -> {});
            assertTrue(next.failureReason, next.completed);
            assertEquals(logs.toString(), 1, logs.stream().filter(l -> l.contains("已启动 Firefox 142 浏览器实例")).count());
        }
    }
}
