package io.github.xunlian.browser;

import static org.junit.Assert.*;

import com.sun.net.httpserver.HttpServer;
import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.http.HttpFetcher;
import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.report.ReportExporter;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * 验证浏览器复核的保守判定、原始状态保留及报告证据导出。
 *
 * @author zanghaibin
 */
public class BrowserReviewTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void requiresSuccessfulDocumentAndVisibleContent() {
        assertTrue(BrowserReview.confirmsAccess(200, "网站首页", "<body>网站首页</body>"));
        assertFalse(BrowserReview.confirmsAccess(412, "有内容", "<body>有内容</body>"));
        assertFalse(BrowserReview.confirmsAccess(-1, "有内容", "<body>有内容</body>"));
        assertFalse(BrowserReview.confirmsAccess(200, " ", "<script>challenge()</script>"));
        assertFalse(BrowserReview.confirmsAccess(200, "请完成安全验证", "<body>请完成安全验证</body>"));
        assertFalse(
                BrowserReview.confirmsAccess(200, "Access denied", "<body>Access denied</body>"));
    }

    @Test
    public void firefoxConfirmsImageOnlyWhenItLoadsAndReturnsSuccess() throws Exception {
        String driver = System.getenv("XUNLIAN_TEST_GECKODRIVER");
        if (driver == null || driver.isBlank()) driver = System.getenv("LINKCHECKER_TEST_GECKODRIVER");
        Assume.assumeTrue(driver != null && !driver.isBlank());
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", output);
        byte[] image = output.toByteArray();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            int status = path.equals("/denied.png") ? 403 : 200;
            byte[] body = path.equals("/damaged.png") ? new byte[] {1} : image;
            exchange.getResponseHeaders().set("Content-Type", "image/png");
            exchange.sendResponseHeaders(status, body.length);
            try (var stream = exchange.getResponseBody()) {
                stream.write(body);
            }
        });
        server.start();
        var config = new CrawlConfig();
        config.geckoDriverPath = driver;
        config.browserCount = 1;
        config.renderWaitMs = 2200;
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        try (var browser = new BrowserPool(config, message -> {})) {
            BrowserReview loaded = browser.review(base + "/loaded.png");
            assertEquals(loaded.detail(), 200, loaded.status());
            assertTrue(loaded.detail(), loaded.accessible());
            assertFalse(browser.review(base + "/damaged.png").accessible());
            BrowserReview denied = browser.review(base + "/denied.png");
            assertEquals(denied.detail(), 403, denied.status());
            assertFalse(denied.accessible());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void ignoresHiddenVerificationMarkupButRejectsVisibleChallenge() {
        assertTrue(BrowserReview.confirmsAccess(200, "正常栏目内容", "<div style='display:none'>验证码</div><script>captcha()</script>"));
        assertFalse(BrowserReview.confirmsAccess(200, "请完成验证码后继续", "<body>请完成验证码后继续</body>"));
    }

    @Test
    public void retains412WhenBrowserCanAccess() {
        LinkRecord record = original412();
        record.applyBrowserReview(
                new BrowserReview(
                        200,
                        "https://example.test/",
                        "首页",
                        "<body>首页</body>",
                        true,
                        "浏览器可访问（主文档 HTTP 200）"));
        assertEquals(412, record.status);
        assertEquals(LinkRecord.Level.OK, record.level);
        assertTrue(record.browserAccessible);
        assertTrue(record.accessSummary().contains("浏览器已确认访问正常"));
        assertEquals(200, record.browserStatus);
        assertEquals("http://example.test/", record.finalUrl);
        assertTrue(record.error.contains("原始 HTTP 412"));
        assertTrue(record.error.contains("浏览器可访问"));
    }

    @Test
    public void http200WithChallengeDoesNotClearWarning() {
        LinkRecord record = original412();
        record.applyBrowserReview(new BrowserReview(200, record.url, "验证", "<body>验证码</body>", false, "需人工确认"));
        assertEquals(LinkRecord.Level.WARN, record.level);
        assertFalse(record.browserAccessible);
    }

    @Test
    public void unknownStatusDoesNotClearWarning() {
        LinkRecord record = original412();
        record.applyBrowserReview(new BrowserReview(-1, record.url, "标题", "<body>内容</body>", true, "状态未知"));
        assertEquals(LinkRecord.Level.WARN, record.level);
        assertFalse(record.browserAccessible);
    }

    @Test
    public void unavailableBrowserRemainsWarning() {
        LinkRecord record = original412();
        record.applyBrowserReview(BrowserReview.unavailable("Firefox 启动失败，需人工确认"));
        assertEquals(412, record.status);
        assertEquals(-1, record.browserStatus);
        assertEquals(LinkRecord.Level.WARN, record.level);
        assertTrue(record.error.contains("需人工确认"));
    }

    @Test
    public void reportsContainBothHttpAndBrowserEvidence() throws Exception {
        LinkRecord record = original412();
        record.applyBrowserReview(
                new BrowserReview(
                        200, "https://example.test/", "首页", "<body>首页</body>", true, "浏览器可访问"));
        Crawler.Summary summary = new Crawler.Summary();
        summary.site = "example.test";
        summary.startUrl = record.url;
        summary.finished = true;
        var html = folder.newFile("report.html");
        var csv = folder.newFile("report.csv");
        ReportExporter.exportHtml(html, List.of(record), summary);
        ReportExporter.exportCsv(csv, List.of(record));
        String htmlText = Files.readString(html.toPath());
        String csvText = Files.readString(csv.toPath());
        assertTrue(htmlText.contains("\"s\":412"));
        assertTrue(htmlText.contains("\"browserStatus\":200"));
        assertTrue(htmlText.contains("浏览器可访问"));
        assertFalse(htmlText.contains("/*__DATA__*/null"));
        assertTrue(csvText.contains("浏览器状态码"));
        assertTrue(csvText.contains("\"412\""));
        assertTrue(csvText.contains("\"200\""));
    }

    private LinkRecord original412() {
        HttpFetcher.Response response = new HttpFetcher.Response();
        response.status = 412;
        response.finalUrl = "http://example.test/";
        LinkRecord record = new LinkRecord("http://example.test/", true);
        record.apply(response);
        return record;
    }
}
