package io.github.xunlian.crawler;

import static org.junit.Assert.*;
import com.sun.net.httpserver.HttpServer;
import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.model.*;
import io.github.xunlian.storage.*;
import io.github.xunlian.report.ReportExporter;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

/**
 * 使用本地服务验证隐藏源码、深度边界文本、错误响应、关闭检测及历史/报告的脱敏结果。
 *
 * @author zanghaibin
 */
public class ContentInspectionTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));
    private HttpServer server;
    private String root;
    @Before public void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String type = path.equals("/json") ? "application/json" : "text/html";
            String text = switch (path) {
                case "/" -> "<input hidden value='11010519491231002X'><!-- 13800138000 -->"
                        + "<a href='/json'>json</a><a href='/error'>error</a><a href='/clean'>clean</a>";
                case "/json" -> "{\"phone\":\"13900139000\",\"hidden\":true}";
                case "/error" -> "<script>var phone='13700137000';</script>";
                default -> "<html><body>clean</body></html>";
            };
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", type + ";charset=UTF-8");
            exchange.sendResponseHeaders(path.equals("/error") ? 404 : 200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        root = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }
    @After public void stopServer() { if (server != null) server.stop(0); }

    private Crawler scan(boolean enabled) throws Exception {
        CrawlConfig cfg = new CrawlConfig();
        cfg.startUrl = root;
        cfg.checkSensitiveContent = enabled;
        cfg.renderMode = CrawlConfig.RenderMode.OFF;
        cfg.maxDepth = 1;
        cfg.delayMs = 0;
        CountDownLatch done = new CountDownLatch(1);
        Crawler crawler = new Crawler(cfg, new Crawler.Listener() {
            public void onIssue(LinkRecord record) {}
            public void onLog(String message) {}
            public void onFinished(boolean stopped) { done.countDown(); }
        });
        crawler.start();
        try { assertTrue(done.await(10, TimeUnit.SECONDS)); }
        finally { if (!crawler.summary().finished) crawler.stop(); }
        return crawler;
    }

    @Test public void detectsSourceAndJsonAtDepthLimitWhilePreservingHttpResults() throws Exception {
        Crawler crawler = scan(true);
        assertEquals(4, crawler.summary().checked);
        assertEquals(0, crawler.summary().warn);
        assertEquals(1, crawler.summary().broken);
        Map<String, LinkRecord> records = new HashMap<>();
        crawler.getAllRecords().forEach(r -> records.put(r.url, r));
        assertEquals(LinkRecord.Level.OK, records.get(root).level);
        assertFalse(records.get(root).resultReason().contains("敏感"));
        assertTrue(crawler.getIssues().contains(records.get(root)));
        assertEquals(200, records.get(root).status);
        assertTrue(records.get(root + "json").contentScan.hasFindings());
        assertEquals(LinkRecord.Level.BROKEN, records.get(root + "error").level);
        assertTrue(records.get(root + "error").contentScan.hasFindings());
        assertFalse(records.get(root + "error").responseSnippet.contains("13700137000"));
        assertEquals(LinkRecord.Level.OK, records.get(root + "clean").level);
    }

    @Test public void persistsAndExportsOnlyMaskedFindings() throws Exception {
        Crawler crawler = scan(true);
        Path database = folder.getRoot().toPath().resolve("history");
        ScanHistoryStore store = new ScanHistoryStore(new AppDatabase(database));
        String id = store.start("test", "manual");
        store.save(id, List.of(crawler.summary()), crawler.getAllRecords(), false);
        var snapshot = new ScanHistoryStore(new AppDatabase(database)).load(id);
        assertTrue(snapshot.records().stream().anyMatch(r -> r.contentSummary().contains("身份证号 1 个")));
        Path csv = folder.getRoot().toPath().resolve("content.csv");
        ReportExporter.exportCsv(csv.toFile(), snapshot.records());
        Path html = folder.getRoot().toPath().resolve("content.html");
        ReportExporter.exportHtml(html.toFile(), snapshot.records(), snapshot.summaries(), snapshot.records());
        for (Path file : List.of(csv, html)) {
            String output = Files.readString(file);
            assertTrue(output.contains("内容检测"));
            assertTrue(output.contains("138****8000"));
            assertFalse(output.contains("11010519491231002X"));
            assertFalse(output.contains("13800138000"));
            assertFalse(output.contains("13700137000"));
        }
        CrawlConfig cfg = new CrawlConfig();
        cfg.checkSensitiveContent = false;
        var settings = new CrawlSettingsStore(folder.getRoot().toPath().resolve("settings.properties"));
        settings.save(cfg);
        assertFalse(settings.load().checkSensitiveContent);
        assertFalse(cfg.copyForSite(root).checkSensitiveContent);
    }

    @Test public void disablingContentInspectionPreservesLinkOnlyBehavior() throws Exception {
        Crawler crawler = scan(false);
        assertEquals(0, crawler.summary().warn);
        assertTrue(crawler.getAllRecords().stream().allMatch(r -> r.contentScan == null));
    }
}
