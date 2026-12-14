package io.github.xunlian.crawler;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.http.HttpFetcher;
import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.util.UrlUtil;
import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 验证参数规则仅合并明确指定的普通站内地址，并保留实际请求及原始别名。
 *
 * @author zanghaibin
 */
public class SiteRulesTest {
    @Test public void directoryEntryCrawlsOnlyItsOwnPages() throws Exception {
        String entry = "http://example.test/credit/";
        CrawlConfig config = new CrawlConfig().copyForSite(entry);
        config.renderMode = CrawlConfig.RenderMode.OFF;
        config.delayMs = 0;
        config.checkExternal = false;
        CountDownLatch done = new CountDownLatch(1);
        HttpFetcher fetcher = new Fetcher() {
            @Override public Response request(String url, String method, boolean body) {
                Response response = super.request(url, method, body);
                response.body = (entry.equals(url)
                        ? "<a href='list'>站内</a><a href='/credit-other/list'>相邻目录</a><a href='/'>首页</a>"
                        : "ok").getBytes(StandardCharsets.UTF_8);
                return response;
            }
        };
        Crawler crawler = new Crawler(config, new Crawler.Listener() {
            public void onIssue(LinkRecord r) {}
            public void onLog(String message) {}
            public void onFinished(boolean stopped) { done.countDown(); }
        }, fetcher, null);
        try {
            crawler.start();
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertEquals("example.test/credit/", crawler.summary().site);
            assertEquals(java.util.Set.of(entry, entry + "list"), crawler.getAllRecords().stream()
                    .filter(record -> record.internal).map(record -> record.url).collect(java.util.stream.Collectors.toSet()));
            assertEquals(2, crawler.summary().pagesParsed);
        } finally {
            crawler.stop();
        }
    }

    @Test public void queryKeyRetainsPaginationSignaturesAndCase() {
        String u = "https://example.test/list?page=2&token=abc&utm_source=x&Page=3";
        assertEquals("https://example.test/list?page=2&token=abc&Page=3", UrlUtil.dedupKey(u, "utm_source"));
        assertEquals(u, UrlUtil.dedupKey(u, ""));
        assertEquals("https://example.test/", UrlUtil.dedupKey("https://example.test/?%75tm_source=x", "utm_source"));
    }
    @Test public void configuredDedupVisitsOriginalAddressAndPreservesAliases() throws Exception {
        CrawlConfig c = new CrawlConfig(); c.startUrl = "http://example.test/";
        c.renderMode = CrawlConfig.RenderMode.OFF; c.delayMs = 0;
        c.ignoredQueryParameters = "utm_source"; c.checkSensitiveContent = false;
        Fetcher fetcher = new Fetcher(); CountDownLatch done = new CountDownLatch(1);
        Crawler crawler = new Crawler(c, new Crawler.Listener() {
            public void onIssue(LinkRecord r) {} public void onLog(String s) {}
            public void onFinished(boolean stopped) { done.countDown(); }
        }, fetcher, null);
        try {
            crawler.start(); assertTrue(done.await(5, TimeUnit.SECONDS));
            assertEquals(3, fetcher.calls.get());
            LinkRecord page = crawler.getAllRecords().stream().filter(r -> r.url.contains("page=1")).findFirst().orElseThrow();
            assertTrue(page.url.contains("utm_source="));
            assertEquals(1, page.urlAliases.size());
            assertTrue(page.contentSummary().contains("本次已关闭"));
            assertTrue(page.accessSummary().contains("访问成功"));
            assertTrue(page.dynamicSummary().contains("已关闭"));
        } finally { crawler.stop(); }
    }
    @Test public void forcedPathRendersStaticPageInAutoMode() throws Exception {
        CrawlConfig c = new CrawlConfig(); c.startUrl = "http://example.test/";
        c.renderMode = CrawlConfig.RenderMode.AUTO; c.forceRenderPaths = "^/$"; c.delayMs = 0;
        CountDownLatch done = new CountDownLatch(1); Browser browser = new Browser(c);
        Crawler crawler = new Crawler(c, new Crawler.Listener() {
            public void onIssue(LinkRecord r) {} public void onLog(String s) {}
            public void onFinished(boolean stopped) { done.countDown(); }
        }, new Fetcher(), browser);
        try {
            crawler.start(); assertTrue(done.await(5, TimeUnit.SECONDS));
            assertEquals(1, browser.renders.get());
            assertEquals(1, crawler.summary().renderedPages);
            LinkRecord root = crawler.getAllRecords().stream().filter(r -> r.url.endsWith("/")).findFirst().orElseThrow();
            assertEquals("在本次范围内完成", root.dynamicSummary());
        } finally { crawler.stop(); }
    }
    /**
     * 统计被路径规则选中的浏览器任务，避免测试访问外部网站。
     * @author zanghaibin
     */
    private static class Browser extends io.github.xunlian.browser.BrowserPool {
        final AtomicInteger renders = new AtomicInteger();
        Browser(CrawlConfig c) { super(c, message -> {}); }
        @Override public RenderResult renderAndExtract(String url, java.util.function.Consumer<String> link) {
            renders.incrementAndGet(); RenderResult result = new RenderResult(); result.completed = true; return result;
        }
    }
    /**
     * 返回带跟踪参数的重复页面及不同分页的本地模拟响应。
     * @author zanghaibin
     */
    private static class Fetcher extends HttpFetcher {
        final AtomicInteger calls = new AtomicInteger();
        Fetcher() { super(1000, false); }
        public Response request(String url, String method, boolean body) {
            calls.incrementAndGet(); Response r = new Response(); r.status = 200; r.finalUrl = url;
            r.contentType = "text/html"; r.charset = "UTF-8";
            r.body = (url.endsWith("/") ? "<a href='/list?page=1&utm_source=a'>a</a><a href='/list?page=1&utm_source=b'>b</a><a href='/list?page=2&utm_source=a'>c</a>" : "ok").getBytes(StandardCharsets.UTF_8);
            return r;
        }
    }
}
