package io.github.xunlian.browser;

import static org.junit.Assert.*;

import com.google.gson.Gson;

import org.junit.Test;

import java.util.*;

/**
 * 用离线 CDP 事件验证接口方法、来源、重定向、响应失败和不完整请求的关联，不依赖真实网站。
 *
 * @author zanghaibin
 */
public class BrowserNetworkCollectorTest {
    private void event(BrowserNetworkCollector collector, String name, Map<String, Object> params) {
        collector.accept(
                new Gson()
                        .toJson(
                                Map.of(
                                        "message",
                                        Map.of("method", "Network." + name, "params", params))));
    }

    private void request(
            BrowserNetworkCollector collector, String id, String type, String method, String url) {
        event(
                collector,
                "requestWillBeSent",
                Map.of(
                        "requestId",
                        id,
                        "type",
                        type,
                        "documentURL",
                        "https://site.test/page",
                        "request",
                        Map.of(
                                "url",
                                url,
                                "method",
                                method,
                                "headers",
                                Map.of("Authorization", "secret"),
                                "postData",
                                "secret-body")));
    }

    @Test
    public void capturesPostAndGetWithoutPayloadAndIgnoresOtherResourceTypes() {
        var c = new BrowserNetworkCollector("https://site.test/");
        request(c, "post", "Fetch", "POST", "https://site.test/api");
        event(
                c,
                "responseReceived",
                Map.of(
                        "requestId",
                        "post",
                        "type",
                        "Fetch",
                        "response",
                        Map.of("status", 201, "mimeType", "application/json")));
        event(c, "loadingFinished", Map.of("requestId", "post"));
        request(c, "xhr", "XHR", "GET", "https://site.test/missing");
        event(c, "responseReceived", Map.of("requestId", "xhr", "response", Map.of("status", 404)));
        event(c, "loadingFinished", Map.of("requestId", "xhr"));
        request(c, "image", "Image", "GET", "https://site.test/image.png");
        assertEquals(2, c.snapshot().size());
        var post = c.snapshot().get(0);
        assertEquals("POST", post.method());
        assertEquals(201, post.status());
        assertTrue(post.completed());
        assertEquals("https://site.test/page", post.source());
        assertFalse(c.snapshot().toString().contains("secret"));
        assertEquals(404, c.snapshot().get(1).status());
    }

    @Test
    public void preservesRedirectAndSeparatesCancellationFromHttpStatus() {
        var c = new BrowserNetworkCollector("https://site.test/");
        request(c, "redirect", "Fetch", "GET", "https://site.test/old");
        event(
                c,
                "requestWillBeSent",
                Map.of(
                        "requestId",
                        "redirect",
                        "type",
                        "Fetch",
                        "request",
                        Map.of("url", "https://site.test/new", "method", "GET"),
                        "redirectResponse",
                        Map.of("status", 302)));
        event(
                c,
                "responseReceived",
                Map.of("requestId", "redirect", "response", Map.of("status", 200)));
        event(
                c,
                "loadingFailed",
                Map.of("requestId", "redirect", "errorText", "net::ERR_ABORTED", "canceled", true));
        var rows = c.snapshot();
        assertEquals(2, rows.size());
        assertEquals(302, rows.get(0).status());
        assertTrue(rows.get(0).completed());
        assertEquals("https://site.test/new", rows.get(1).url());
        assertEquals(200, rows.get(1).status());
        assertFalse(rows.get(1).completed());
        assertTrue(rows.get(1).failure().contains("浏览器取消"));
    }

    @Test
    public void retainsCorsAndPendingRequestsAndToleratesBrokenEvents() {
        var c = new BrowserNetworkCollector("https://site.test/");
        request(c, "cors", "XHR", "GET", "https://api.test/data");
        event(
                c,
                "loadingFailed",
                Map.of(
                        "requestId",
                        "cors",
                        "errorText",
                        "net::ERR_FAILED",
                        "corsErrorStatus",
                        Map.of("corsError", "MissingAllowOriginHeader")));
        request(c, "pending", "Fetch", "GET", "https://site.test/slow");
        c.accept("invalid-json");
        c.accept("{}");
        assertEquals(2, c.snapshot().size());
        assertTrue(c.snapshot().get(0).failure().contains("CORS=MissingAllowOriginHeader"));
        assertEquals(-1, c.snapshot().get(1).status());
        assertFalse(c.snapshot().get(1).completed());
        assertTrue(c.hasPending());
    }
}
