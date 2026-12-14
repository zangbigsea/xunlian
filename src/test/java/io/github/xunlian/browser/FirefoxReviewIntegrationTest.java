package io.github.xunlian.browser;

import com.sun.net.httpserver.HttpServer;
import io.github.xunlian.config.CrawlConfig;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.junit.Assume;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * 使用真实 Firefox 验证主文档状态、重定向和锚点，不让子框架错误覆盖正常主页面。
 *
 * @author zanghaibin
 */
public class FirefoxReviewIntegrationTest {
    @Test public void preservesDocumentEvidenceAcrossReusedNavigations() throws Exception {
        String gecko = System.getenv("XUNLIAN_TEST_GECKODRIVER");
        Assume.assumeTrue(gecko != null && !gecko.isBlank());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            int status = switch (path) {
                case "/missing", "/upgrade-from-404" -> 404;
                case "/verification" -> 521;
                default -> 200;
            };
            if (path.equals("/redirect")) {
                exchange.getResponseHeaders().set("Location", "/page#section");
                exchange.sendResponseHeaders(302, -1); exchange.close(); return;
            }
            String site = "<nav><a href='/news'>新闻</a><a href='/services'>办事</a>"
                    + "<a href='/contact'>联系</a></nav><main><p>"
                    + "本栏目提供公开信息和查询服务。".repeat(16)
                    + "</p></main>";
            String body = switch (path) {
                case "/missing" -> "<h1>页面不存在</h1>";
                case "/site" -> site + "<form hidden><label>请输入验证码 <input></label></form>"
                        + "<script>setInterval(()=>document.body.toggleAttribute('data-animation'), 50)</script>";
                case "/gate" -> site + "<dialog><p>请输入验证码</p></dialog>"
                        + "<script>document.querySelector('dialog').showModal()</script>";
                case "/verification" -> "<script>/* checking your browser */</script>";
                case "/soft-unavailable" -> "<title>503</title><h1>服务暂时不可用</h1>";
                default -> "<h1>正常页面内容</h1><div style='display:none'>验证码</div><iframe src='/missing'></iframe>";
            };
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html;charset=UTF-8");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes); exchange.close();
        });
        server.start();
        HttpServer upgradedServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upgradedServer.createContext("/upgraded-ok", exchange -> {
            byte[] bytes = "<h1>升级后正常门户</h1>".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html;charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        upgradedServer.start();
        int closedPort;
        try (var unused = new java.net.ServerSocket(0)) {
            closedPort = unused.getLocalPort();
        }
        String upgradedRoot = "http://127.0.0.1:" + upgradedServer.getAddress().getPort();
        String root = "http://127.0.0.1:" + server.getAddress().getPort();
        CrawlConfig cfg = new CrawlConfig(); cfg.startUrl = root; cfg.geckoDriverPath = gecko;
        cfg.renderWaitMs = 2200;
        try (BrowserPool pool = new BrowserPool(cfg, message -> {}) {
            @Override
            protected String httpsUpgradeUrl(String url) {
                if (url.equals(root + "/upgrade-from-404")) return upgradedRoot + "/upgraded-ok";
                if (url.equals(root + "/fallback-to-http")) return "http://127.0.0.1:" + closedPort + "/unreachable";
                return super.httpsUpgradeUrl(url);
            }
        }) {
            BrowserReview normal = pool.review(root + "/page#section");
            assertEquals(normal.detail(), 200, normal.status()); assertTrue(normal.detail(), normal.accessible());
            BrowserReview missing = pool.review(root + "/missing");
            assertEquals(404, missing.status()); assertFalse(missing.accessible());
            BrowserReview redirected = pool.review(root + "/redirect");
            assertEquals(200, redirected.status()); assertTrue(redirected.detail(), redirected.accessible());
            assertTrue(redirected.finalUrl(), redirected.finalUrl().contains("/page"));
            pool.useContentScope(url -> false);
            BrowserReview upgraded = pool.review(root + "/upgrade-from-404");
            assertEquals(upgraded.detail(), 200, upgraded.status());
            assertTrue(upgraded.detail(), upgraded.accessible());
            assertTrue(upgraded.detail(), upgraded.detail().contains("HTTPS 自动升级"));
            BrowserReview fallback = pool.review(root + "/fallback-to-http");
            assertEquals(fallback.detail(), 200, fallback.status());
            assertTrue(fallback.detail(), fallback.accessible());
            BrowserReview site = pool.review(root + "/site");
            assertTrue(site.detail(), site.accessible());
            BrowserReview gate = pool.review(root + "/gate");
            assertEquals(200, gate.status()); assertFalse(gate.detail(), gate.accessible());
            BrowserReview verification = pool.review(root + "/verification");
            assertEquals(521, verification.status()); assertFalse(verification.accessible());
            assertTrue(verification.detail(), verification.detail().contains("仍停留在访问验证页"));
            BrowserReview softUnavailable = pool.review(root + "/soft-unavailable");
            assertEquals(200, softUnavailable.status()); assertFalse(softUnavailable.detail(), softUnavailable.accessible());
        } finally {
            upgradedServer.stop(0);
            server.stop(0);
        }
    }
}
