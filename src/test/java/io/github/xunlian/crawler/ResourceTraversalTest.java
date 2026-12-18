package io.github.xunlian.crawler;

import static org.junit.Assert.*;

import io.github.xunlian.browser.BrowserPool;
import io.github.xunlian.browser.BrowserReview;
import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.http.HttpFetcher;
import io.github.xunlian.model.LinkRecord;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/**
 * 验证样式表递归、来源链、资源开关与排除项清单，避免只检查 CSS 文件本身。
 *
 * @author zanghaibin
 */
public class ResourceTraversalTest {
    @Test
    public void inlineScriptKeepsLiteralLinksAndIgnoresUnfinishedDynamicUrls() throws Exception {
        Crawler crawler = run(false, false, "", new ResourceFetcher("""
                <script>
                    window.location.href = '/detail?id=' + row.id;
                    document.write('<a href="/help">帮助</a>');
                </script>
                """));
        Map<String, LinkRecord> records = index(crawler);
        assertTrue(records.containsKey("https://example.test/help"));
        assertFalse(records.containsKey("https://example.test/detail?id="));
    }

    @Test
    public void followsInternalCssImportsAndChecksExternalStylesheetsWithoutParsing() throws Exception {
        Crawler crawler = run(true, true, "");
        Map<String, LinkRecord> records = index(crawler);
        LinkRecord missing = records.get("https://example.test/static/images/broken.png");
        assertNotNull(missing);
        assertEquals(404, missing.status);
        assertTrue(missing.sources.contains("https://example.test/css/main.css"));
        assertTrue(records.containsKey("https://example.test/static/styles/nested.css"));
        assertTrue(records.containsKey("https://example.test/inline.png"));
        assertTrue(records.containsKey("https://example.test/attribute.png"));
        assertFalse(records.containsKey("https://cdn.example.test/font.woff2"));
        assertEquals(200, records.get("https://cdn.example.test/base.css").status);
        assertEquals(1, crawler.summary().pagesParsed);
        assertEquals(records.size(), crawler.summary().checked);
    }

    @Test
    public void resourcesSwitchStopsCssAndInlineDiscovery() throws Exception {
        Crawler crawler = run(false, true, "");
        assertEquals(1, crawler.summary().checked);
        assertEquals(1, crawler.getAllRecords().size());
    }

    @Test
    public void exclusionsAndExternalScopeRemainVisibleInInventory() throws Exception {
        Crawler crawler = run(true, false, "broken.png");
        Map<String, LinkRecord> records = index(crawler);
        assertEquals(
                LinkRecord.Level.SKIPPED,
                records.get("https://example.test/static/images/broken.png").level);
        assertEquals(
                LinkRecord.Level.SKIPPED, records.get("https://cdn.example.test/base.css").level);
        assertFalse(records.containsKey("https://cdn.example.test/font.woff2"));
        assertEquals(2, crawler.summary().excluded);
        assertEquals(
                crawler.summary().discovered,
                crawler.summary().checked + crawler.summary().excluded);
    }

    @Test
    public void verificationAndServerErrorsTriggerReviewButMissingPageDoesNot() throws Exception {
        CrawlConfig cfg = new CrawlConfig();
        cfg.startUrl = "https://example.test/";
        cfg.delayMs = 0;
        cfg.maxDepth = 1;
        cfg.renderMode = CrawlConfig.RenderMode.AUTO;
        CountDownLatch finished = new CountDownLatch(1);
        var reviewed = java.util.concurrent.ConcurrentHashMap.<String>newKeySet();
        var browser =
                new BrowserPool(cfg, message -> {}) {
                    @Override
                    public BrowserReview review(
                            String url) {
                        reviewed.add(url);
                        return BrowserReview.unavailable(
                                "验证未通过，需确认");
                    }
                };
        HttpFetcher fetcher =
                new HttpFetcher(1000, false) {
                    @Override
                    public Response request(String url, String method, boolean body) {
                        Response response = new Response();
                        response.finalUrl = url;
                        if (url.equals(cfg.startUrl)) {
                            response.status = 200;
                            response.charset = "UTF-8";
                            response.body =
                                    ("<a href='/challenge'>验证响应</a><a href='/ordinary'>普通错误</a>"
                                                     + "<a href='/nonstandard'>非标准响应</a><a href='/missing'>不存在</a>")
                                            .getBytes(StandardCharsets.UTF_8);
                        } else {
                            response.status = switch (java.net.URI.create(url).getPath()) {
                                case "/missing" -> 404;
                                case "/nonstandard" -> 430;
                                default -> 521;
                            };
                            if (url.endsWith("challenge"))
                                response.accessRestriction = "Cookie 验证页";
                        }
                        return response;
                    }
                };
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
                        browser);
        crawler.start();
        try {
            assertTrue(finished.await(5, TimeUnit.SECONDS));
            assertEquals(
                     Set.of("https://example.test/challenge", "https://example.test/nonstandard", "https://example.test/ordinary"),
                    reviewed);
            assertEquals(2, crawler.summary().warn);
            assertEquals(2, crawler.summary().broken);
            assertEquals(521, index(crawler).get("https://example.test/challenge").status);
            assertNull(index(crawler).get("https://example.test/ordinary").accessRestriction);
        } finally {
            crawler.stop();
        }
    }

    @Test
    public void configurationSnapshotIsIndependentOfLaterEdits() {
        CrawlConfig cfg = new CrawlConfig();
        cfg.startUrl = "https://example.test/";
        cfg.renderMode = CrawlConfig.RenderMode.OFF;
        cfg.threads = 2;
        Crawler crawler =
                new Crawler(
                        cfg,
                        new Crawler.Listener() {
                            public void onIssue(LinkRecord record) {}

                            public void onLog(String message) {}

                            public void onFinished(boolean stopped) {}
                        });
        cfg.threads = 100;
        assertEquals(2, crawler.summary().config.threads);
        crawler.summary().config.threads = 80;
        assertEquals(2, crawler.summary().config.threads);
    }

    private Map<String, LinkRecord> index(Crawler crawler) {
        Map<String, LinkRecord> records = new HashMap<>();
        for (LinkRecord record : crawler.getAllRecords())
            assertNull(records.put(record.url, record));
        return records;
    }

    private Crawler run(boolean resources, boolean external, String excludes) throws Exception {
        return run(resources, external, excludes, new ResourceFetcher());
    }

    private Crawler run(boolean resources, boolean external, String excludes, HttpFetcher fetcher) throws Exception {
        CrawlConfig cfg = new CrawlConfig();
        cfg.startUrl = "https://example.test/";
        cfg.checkResources = resources;
        cfg.checkExternal = external;
        cfg.excludes = excludes;
        cfg.renderMode = CrawlConfig.RenderMode.OFF;
        cfg.delayMs = 0;
        cfg.maxDepth = 1;
        CountDownLatch finished = new CountDownLatch(1);
        Crawler crawler =
                new Crawler(
                        cfg,
                        new Crawler.Listener() {
                            @Override
                            public void onIssue(LinkRecord record) {}

                            @Override
                            public void onLog(String message) {}

                            @Override
                            public void onFinished(boolean stopped) {
                                finished.countDown();
                            }
                        },
                        fetcher,
                        null);
        crawler.start();
        if (!finished.await(5, TimeUnit.SECONDS)) {
            crawler.stop();
            fail("资源递归未结束，可能存在循环");
        }
        return crawler;
    }

    @Test
    public void extractsResponsiveSrcsetCandidatesWhenResourcesEnabled() throws Exception {
        String html =
                "<img src='/img/base.png' srcset='/img/hero-1x.png 1x, /img/hero-2x.png 2x'>"
                        + "<picture><source srcset='/img/wide-800.webp 800w,"
                        + " /img/broken.png 1600w'></picture>";
        Crawler withRes = run(true, false, "hero-2x.png", new ResourceFetcher(html));
        Map<String, LinkRecord> records = index(withRes);
        assertEquals(200, records.get("https://example.test/img/base.png").status);
        assertEquals(200, records.get("https://example.test/img/hero-1x.png").status);
        assertEquals(LinkRecord.Level.SKIPPED, records.get("https://example.test/img/hero-2x.png").level);
        assertEquals(200, records.get("https://example.test/img/wide-800.webp").status);
        assertEquals(404, records.get("https://example.test/img/broken.png").status);

        Crawler withoutRes = run(false, false, "", new ResourceFetcher(html));
        assertEquals(1, withoutRes.getAllRecords().size());
    }

    /**
     * 模拟重定向样式表、循环导入和站外字体，所有请求均在内存完成。
     *
     * @author zanghaibin
     */
    private static class ResourceFetcher extends HttpFetcher {
        private final String home;

        ResourceFetcher() {
            this("<link rel='stylesheet' href='/css/main.css'>"
                    + "<style>a{background:url('/inline.png')}</style>"
                    + "<p style=\"background:url('/attribute.png')\">测试页面</p>");
        }

        ResourceFetcher(String home) {
            super(1000, false);
            this.home = home;
        }

        @Override
        public Response request(String url, String method, boolean body) {
            Response r = new Response();
            r.status = url.endsWith("broken.png") ? 404 : 200;
            r.finalUrl = url;
            r.charset = "UTF-8";
            String content = "";
            if (url.equals("https://example.test/")) {
                r.contentType = "text/html";
                content = home;
            } else if (url.endsWith("main.css")) {
                r.finalUrl = "https://example.test/static/styles/main.css";
                r.contentType = "text/css";
                content =
                        "@import 'nested.css'; @import 'https://cdn.example.test/base.css';"
                                + "a{background:url('../images/broken.png')}";
            } else if (url.endsWith("nested.css")) {
                r.contentType = "text/css";
                content = "@import '/css/main.css';";
            } else if (url.endsWith("base.css")) {
                r.contentType = "text/css";
                content = "@font-face{src:url(font.woff2)}";
            }
            if (body) r.body = content.getBytes(StandardCharsets.UTF_8);
            return r;
        }
    }
}
