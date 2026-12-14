package io.github.xunlian.crawler;

import static org.junit.Assert.*;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.http.HttpFetcher;
import io.github.xunlian.model.LinkRecord;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/**
 * 验证默认站点图标不会被盲查，显式图标仍按 URL 去重并遵守资源排除规则。
 *
 * @author zanghaibin
 */
public class ImplicitFaviconTest {
    @Test
    public void findsMissingDeclaredIconOnceAcrossPagesAndPreservesSources() throws Exception {
        Fixture f = run("<link rel='icon' href='/favicon.ico'>", true, "", true);
        LinkRecord icon = find(f, "https://example.test/favicon.ico");
        assertEquals(404, icon.status);
        assertEquals(LinkRecord.Level.BROKEN, icon.level);
        assertEquals(1, Collections.frequency(f.requests, icon.url));
        assertEquals(Set.of("https://example.test/", "https://example.test/news"), icon.sources);
    }

    @Test
    public void declaredShortcutIconSuppressesImplicitRequest() throws Exception {
        Fixture f = run("<link rel='shortcut ICON' href='/images/brand.ico'>", true, "", false);
        assertFalse(f.requests.contains("https://example.test/favicon.ico"));
        assertTrue(f.requests.contains("https://example.test/images/brand.ico"));
    }

    @Test
    public void noDefaultIconIsRequestedEvenWithBaseHref() throws Exception {
        Fixture f = run("<base href='https://cdn.example.test/assets/'>", true, "", false);
        assertFalse(f.requests.contains("https://example.test/favicon.ico"));
        assertFalse(f.requests.contains("https://cdn.example.test/favicon.ico"));
    }

    @Test
    public void respectsDisabledResourcesAndRecordsExclusion() throws Exception {
        String declaredIcon = "<link rel='icon' href='/favicon.ico'>";
        Fixture disabled = run(declaredIcon, false, "", false);
        assertEquals(List.of("https://example.test/"), disabled.requests);
        Fixture excluded = run(declaredIcon, true, "favicon.ico", false);
        assertFalse(excluded.requests.contains("https://example.test/favicon.ico"));
        LinkRecord icon = find(excluded, "https://example.test/favicon.ico");
        assertEquals(LinkRecord.Level.SKIPPED, icon.level);
        assertNotNull(icon.excludedReason);
    }

    private LinkRecord find(Fixture f, String url) {
        return f.crawler.getAllRecords().stream()
                .filter(r -> r.url.equals(url))
                .findFirst()
                .orElseThrow();
    }

    private Fixture run(String head, boolean resources, String excludes, boolean child)
            throws Exception {
        CrawlConfig cfg = new CrawlConfig();
        cfg.startUrl = "https://example.test/";
        cfg.renderMode = CrawlConfig.RenderMode.OFF;
        cfg.checkResources = resources;
        cfg.excludes = excludes;
        cfg.maxDepth = 2;
        cfg.delayMs = 0;
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpFetcher fetcher =
                new HttpFetcher(1000, false) {
                    @Override
                    public Response request(String url, String method, boolean body) {
                        requests.add(url);
                        Response response = new Response();
                        response.finalUrl = url;
                        response.charset = "UTF-8";
                        response.status = url.endsWith("/favicon.ico") ? 404 : 200;
                        if (url.endsWith(".ico")) response.contentType = "image/x-icon";
                        else {
                            response.contentType = "text/html";
                            String html =
                                    "<html><head>"
                                            + head
                                            + "</head><body>测试网站"
                                            + (child && url.equals(cfg.startUrl)
                                                    ? "<a href='/news'>新闻</a>"
                                                    : "")
                                            + "</body></html>";
                            if (body) response.body = html.getBytes(StandardCharsets.UTF_8);
                        }
                        return response;
                    }
                };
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
        return new Fixture(crawler, requests);
    }

    /**
     * 保存独立的检测器与请求清单，用于验证重复请求和来源。
     *
     * @author zanghaibin
     */
    private record Fixture(Crawler crawler, List<String> requests) {}
}
