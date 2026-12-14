package io.github.xunlian.crawler;

import static org.junit.Assert.*;

import io.github.xunlian.browser.BrowserNetworkRequest;
import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.http.HttpFetcher;
import io.github.xunlian.model.LinkRecord;

import org.junit.Test;

/**
 * 验证接口结果直接纳入统计、排除规则和来源记录，且不重放请求、不混淆 GET 与 POST。
 *
 * @author zanghaibin
 */
public class BrowserNetworkRequestTest {
    @Test
    public void excludesKnownProbesAndTelemetryButKeepsOrdinaryFailures() {
        var config = new CrawlConfig().copyForSite("https://site.test/");
        config.renderMode = CrawlConfig.RenderMode.OFF;
        var crawler = new Crawler(config, listener(), new HttpFetcher(1000, false), null);
        try {
            crawler.recordBrowserRequest(new BrowserNetworkRequest("https://site.test/sub/itsgonnafail",
                    "GET", "Fetch", null, 404, null, false, "NS_ERROR_WEBSOCKET_CONNECTION_REFUSED"), 1, config.startUrl);
            crawler.recordBrowserRequest(new BrowserNetworkRequest("https://cdn.yeefx.cn/logcount.html?datatype=common_start",
                    "POST", "XHR", null, -1, null, false, null), 1, config.startUrl);
            crawler.recordBrowserRequest(new BrowserNetworkRequest("https://site.test/itsgonnafail",
                    "GET", "Fetch", null, 404, null, true, null), 1, config.startUrl);
            assertEquals(2, crawler.summary().excluded);
            assertEquals(1, crawler.summary().checked);
            assertEquals(1, crawler.summary().broken);
            assertEquals(1, crawler.getIssues().size());
        } finally {
            crawler.stop();
        }
    }

    @Test public void externalResponseKeepsAccessResultWithoutSensitiveFindings() {
        var config = new CrawlConfig().copyForSite("https://site.test/");
        config.checkExternal = true; config.checkSensitiveContent = true;
        config.renderMode = CrawlConfig.RenderMode.OFF;
        var crawler = new Crawler(config, listener(), new HttpFetcher(1000, false), null);
        try {
            var scan = new io.github.xunlian.model.ContentScan();
            scan.inspect("19812348299", "浏览器响应");
            var request = new BrowserNetworkRequest("https://external.test/api", "GET", "Fetch",
                    null, 200, "application/json", true, null, scan);
            crawler.recordBrowserRequest(request, 1, config.startUrl);
            crawler.recordBrowserRequest(request, 1, config.startUrl);
            var record = crawler.getAllRecords().get(0);
            assertEquals(200, record.status); assertEquals(LinkRecord.Level.OK, record.level);
            assertNull(record.contentScan); assertNull(record.textScan);
            assertEquals(Boolean.FALSE, record.contentDetectionEnabled);
            assertEquals(Boolean.FALSE, record.textDetectionEnabled);
            assertTrue(crawler.getIssues().isEmpty());
        } finally { crawler.stop(); }
    }

    @Test public void sensitiveResponsesKeepNormalAccessAndMergeWithoutDuplicateIssues() {
        for (boolean initiallySensitive : new boolean[] {false, true}) {
            var config = new CrawlConfig();
            config.startUrl = "https://site.test/";
            config.renderMode = CrawlConfig.RenderMode.OFF;
            var crawler = new Crawler(config, listener(), new HttpFetcher(1000, false), null);
            try {
                var scan = new io.github.xunlian.model.ContentScan();
                scan.inspect("13800138000", "浏览器响应");
                crawler.recordBrowserRequest(new BrowserNetworkRequest("https://site.test/api", "POST", "Fetch",
                        null, 200, "application/json", true, null, initiallySensitive ? scan : null), 1, config.startUrl);
                var request = new BrowserNetworkRequest("https://site.test/api", "POST", "Fetch",
                        null, 200, "application/json", true, null, scan);
                crawler.recordBrowserRequest(request, 1, config.startUrl);
                crawler.recordBrowserRequest(request, 1, config.startUrl);
                assertEquals(1, crawler.getAllRecords().size());
                assertEquals(1, crawler.getIssues().size());
                assertEquals(0, crawler.summary().warn);
                LinkRecord record = crawler.getAllRecords().get(0);
                assertEquals(LinkRecord.Level.OK, record.level);
                assertEquals(1, record.contentScan.findingCount());
                assertFalse(record.resultReason().contains("手机号"));
            } finally { crawler.stop(); }
        }
    }

    @Test
    public void countsObservedRequestsAndRetainsDifferentMethodsAndFailuresWithoutReplay() {
        var config = new CrawlConfig();
        config.startUrl = "https://site.test/";
        config.renderMode = CrawlConfig.RenderMode.OFF;
        var fetcher =
                new HttpFetcher(1000, false) {
                    @Override
                    public Response request(String url, String method, boolean body) {
                        throw new AssertionError("不能重放浏览器接口请求");
                    }
                };
        var crawler = new Crawler(config, listener(), fetcher, null);
        try {
            crawler.recordBrowserRequest(
                    request("GET", 200, true, null), 1, "https://site.test/page");
            crawler.recordBrowserRequest(
                    request("POST", 404, true, null), 1, "https://site.test/page");
            crawler.recordBrowserRequest(
                    request("POST", 201, true, null), 1, "https://site.test/page");
            crawler.recordBrowserRequest(
                    request("GET", 200, true, null), 1, "https://site.test/other");
            crawler.recordBrowserRequest(
                    request("GET", -1, false, "net::ERR_ABORTED（浏览器取消）"),
                    1,
                    "https://site.test/page");
            assertEquals(4, crawler.getAllRecords().size());
            assertEquals(4, crawler.summary().checked);
            assertEquals(1, crawler.summary().broken);
            assertEquals(1, crawler.summary().warn);
            var get =
                    crawler.getAllRecords().stream().filter(r -> r.status == 200).findFirst().get();
            assertTrue(get.browserNetwork);
            assertEquals(2, get.sources.size());
            assertEquals("GET", get.requestMethod);
            assertTrue(
                    crawler.getIssues().stream()
                            .anyMatch(r -> r.status == 404 && r.requestMethod.equals("POST")));
        } finally {
            crawler.stop();
        }
    }

    @Test
    public void respectsExternalAndUrlExclusions() {
        var config = new CrawlConfig();
        config.startUrl = "https://site.test/";
        config.checkExternal = false;
        config.renderMode = CrawlConfig.RenderMode.OFF;
        config.excludes = "/excluded";
        var crawler = new Crawler(config, listener(), new HttpFetcher(1000, false), null);
        try {
            crawler.recordBrowserRequest(
                    new BrowserNetworkRequest(
                            "https://external.test/api",
                            "POST",
                            "Fetch",
                            null,
                            500,
                            null,
                            true,
                            null),
                    1,
                    "https://site.test/");
            crawler.recordBrowserRequest(
                    new BrowserNetworkRequest(
                            "https://site.test/excluded",
                            "GET",
                            "XHR",
                            null,
                            404,
                            null,
                            true,
                            null),
                    1,
                    "https://site.test/");
            assertEquals(2, crawler.getAllRecords().size());
            assertEquals(0, crawler.summary().checked);
            assertTrue(
                    crawler.getAllRecords().stream()
                            .allMatch(r -> r.level == LinkRecord.Level.SKIPPED));
        } finally {
            crawler.stop();
        }
    }

    private BrowserNetworkRequest request(
            String method, int status, boolean completed, String error) {
        return new BrowserNetworkRequest(
                "https://site.test/api",
                method,
                "Fetch",
                null,
                status,
                "application/json",
                completed,
                error);
    }

    private Crawler.Listener listener() {
        return new Crawler.Listener() {
            public void onIssue(LinkRecord r) {}

            public void onLog(String message) {}

            public void onFinished(boolean stopped) {}
        };
    }
}
