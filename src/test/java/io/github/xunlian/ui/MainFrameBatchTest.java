package io.github.xunlian.ui;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.storage.ScanCheckpointStore;
import java.awt.Component;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * 在独立进程和临时数据库中验证批量切站、后台校对汇总、暂停及停止全部的真实界面流程。
 *
 * @author zanghaibin
 */
public class MainFrameBatchTest {
    @Test public void batchWaitsForAllTextAndStopsEverySite() throws Exception {
        org.junit.Assume.assumeFalse(java.awt.GraphicsEnvironment.isHeadless());
        Path directory = Files.createTempDirectory(Path.of("target").toAbsolutePath(), "batch-ui-");
        Path output = directory.resolve("test.log");
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dfile.encoding=UTF-8",
                "-Djdk.net.unixdomain.tmpdir=" + directory.resolve("socket-fallback"),
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                MainFrameBatchTest.class.getName(), directory.toString())
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue("界面批量回归超时：" + output, process.waitFor(45, TimeUnit.SECONDS));
            assertEquals(Files.readString(output), 0, process.exitValue());
        } finally { if (process.isAlive()) process.destroyForcibly(); }
    }

    public static void main(String[] args) {
        try { exercise(Path.of(args[0])); System.exit(0); }
        catch (Throwable ex) { ex.printStackTrace(); System.exit(1); }
    }

    private static void exercise(Path directory) throws Exception {
        System.setProperty("user.dir", directory.toString());
        var release = new AtomicReference<>(new CountDownLatch(1));
        var releaseFirstPage = new AtomicReference<>(new CountDownLatch(0));
        var executor = java.util.concurrent.Executors.newCachedThreadPool();
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] body;
            if (path.equals("/model")) {
                exchange.getRequestBody().readAllBytes();
                try { release.get().await(20, TimeUnit.SECONDS); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                body = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"{\\\"findings\\\":[]}\"}}]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
            } else {
                if (path.equals("/first")) {
                    try { releaseFirstPage.get().await(20, TimeUnit.SECONDS); }
                    catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                }
                body = ("<html><body><p>普通测试页面 " + path + "</p></body></html>").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            }
            try { exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body); }
            finally { exchange.close(); }
        }); server.start();
        var frame = edt(MainFrame::new);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        var sites = List.of(base + "/first", base + "/second");
        var config = new CrawlConfig().copyForSite(sites.get(0));
        config.renderMode = CrawlConfig.RenderMode.OFF; config.delayMs = 0; config.checkSensitiveContent = false;
        config.textDetection.modelEnabled = true; config.textDetection.model = "test"; config.textDetection.endpoint = base + "/model";
        edt(() -> {
            assertTrue(findComponents(frame, JLabel.class).stream()
                    .noneMatch(label -> "新建检测".equals(label.getText())));
            assertTrue(((JButton) field(frame, "btnStart")).isVisible());
            assertTrue(((JPanel) field(frame, "sourceActions")).isVisible());
            assertFalse(((JPanel) field(frame, "executionActions")).isVisible());
            assertFalse(((JButton) field(frame, "btnRecheck")).isVisible());
            assertTrue(SwingUtilities.isDescendingFrom(
                    (Component) field(frame, "btnRecheck"), (Component) field(frame, "detectionResults")));
            return null;
        });
        try {
            edt(() -> { call(frame, "beginBatch", sites, config, null); return null; });
            await(() -> (int) field(frame, "currentSiteIndex") == 1
                    && crawlers(frame).stream().allMatch(c -> c != null && c.summary().linksFinished));
            edt(() -> {
                assertFalse((boolean) field(frame, "batchFinalized"));
                assertEquals(2, ((List<?>) call(frame, "collectRecords")).size());
                assertTrue(crawlers(frame).stream().noneMatch(c -> c.summary().finished));
                call(frame, "refreshUi");
                assertTrue(((javax.swing.JLabel) field(frame, "statusLabel")).getText().contains("正在等待后台校对"));
                frame.addNotify(); frame.validate();
                assertTrue("网址输入框应充分利用横向空间", ((JTextArea) field(frame, "urlsArea")).getWidth() > 700);
                assertFalse(((JButton) field(frame, "btnStart")).isVisible());
                assertFalse(((JPanel) field(frame, "sourceActions")).isVisible());
                assertTrue(((JPanel) field(frame, "executionActions")).isVisible());
                assertFalse(((JButton) field(frame, "btnRecheck")).isVisible());
                var content = frame.getContentPane();
                var preview = new java.awt.image.BufferedImage(content.getWidth(), content.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
                var graphics = preview.createGraphics();
                try { content.printAll(graphics); } finally { graphics.dispose(); }
                javax.imageio.ImageIO.write(preview, "png", directory.resolve("background-text-preview.png").toFile());
                call(frame, "togglePause");
                assertTrue(crawlers(frame).stream().allMatch(Crawler::isPaused));
                return null;
            });
            await(() -> !(boolean) field(frame, "checkpointSaving"));
            var point = edt(() -> ((ScanCheckpointStore) field(frame, "checkpointStore")).load((String) field(frame, "historyRunId")));
            assertEquals(2, point.sites.size()); assertTrue(point.paused);
            assertTrue(point.sites.stream().allMatch(s -> !s.textUrls.isEmpty()));
            edt(() -> { call(frame, "togglePause"); return null; });
            release.get().countDown();
            await(() -> !(boolean) field(frame, "running") && (boolean) field(frame, "historySaved"));
            edt(() -> {
                assertTrue(crawlers(frame).stream().allMatch(c -> c.summary().finished));
                List<LinkRecord> records = cast(call(frame, "collectRecords"));
                assertEquals(2, records.size()); assertTrue(records.stream().allMatch(r -> r.textScan.checked && !r.textScan.partial));
                assertTrue(((JButton) field(frame, "btnStart")).isVisible());
                assertTrue(((JPanel) field(frame, "sourceActions")).isVisible());
                assertFalse(((JPanel) field(frame, "executionActions")).isVisible());
                assertTrue(((JButton) field(frame, "btnRecheck")).isVisible());
                return null;
            });
            await(() -> !(boolean) field(frame, "checkpointSaving"));
            var completedSecond = edt(() -> crawlers(frame).get(1).checkpoint());
            release.set(new CountDownLatch(1));
            releaseFirstPage.set(new CountDownLatch(1));
            edt(() -> { call(frame, "beginBatch", sites, config, null); return null; });
            await(() -> (int) field(frame, "currentSiteIndex") == 0);
            edt(() -> {
                // 恢复批次可能出现前站校对未完、后站已完成的非连续完成状态。
                List<Crawler.Checkpoint> seeds = cast(field(frame, "batchSites"));
                seeds.set(1, completedSecond);
                releaseFirstPage.get().countDown();
                return null;
            });
            await(() -> (int) field(frame, "currentSiteIndex") == 1 && crawlers(frame).get(1).summary().finished);
            edt(() -> {
                assertFalse((boolean) field(frame, "batchFinalized"));
                assertEquals(2, ((List<?>) call(frame, "collectRecords")).size());
                return null;
            });
            release.get().countDown();
            await(() -> !(boolean) field(frame, "running") && (boolean) field(frame, "historySaved"));
            release.set(new CountDownLatch(1));
            edt(() -> { call(frame, "beginBatch", sites, config, null); return null; });
            await(() -> !(boolean) field(frame, "batchTransition")
                    && (int) field(frame, "currentSiteIndex") == 1
                    && crawlers(frame).stream().allMatch(c -> c != null && c.summary().linksFinished));
            edt(() -> { call(frame, "stopAllCrawl"); return null; });
            await(() -> !(boolean) field(frame, "running") && (boolean) field(frame, "historySaved"));
            edt(() -> {
                assertTrue(crawlers(frame).stream().allMatch(c -> c.summary().stopped && c.summary().finished));
                assertEquals(2, ((List<?>) call(frame, "collectRecords")).size());
                return null;
            });
        } finally {
            releaseFirstPage.get().countDown();
            release.get().countDown();
            for (Crawler crawler : edt(() -> crawlers(frame))) if (crawler != null) { crawler.stop(); crawler.awaitStopped(); }
            edt(() -> { frame.dispose(); return null; }); server.stop(0); executor.shutdownNow();
        }
    }

    private static <T extends Component> List<T> findComponents(Component root, Class<T> type) {
        List<T> found = new java.util.ArrayList<>();
        if (type.isInstance(root)) found.add(type.cast(root));
        if (root instanceof java.awt.Container container)
            for (Component child : container.getComponents()) found.addAll(findComponents(child, type));
        return found;
    }

    private static List<Crawler> crawlers(MainFrame frame) { return cast(field(frame, "batchCrawlers")); }
    @SuppressWarnings("unchecked") private static <T> T cast(Object value) { return (T) value; }
    private static Object field(Object target, String name) {
        try { var field = target.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(target); }
        catch (ReflectiveOperationException ex) { throw new IllegalStateException(ex); }
    }
    private static Object call(Object target, String name, Object... args) {
        try {
            var method = java.util.Arrays.stream(target.getClass().getDeclaredMethods())
                    .filter(m -> m.getName().equals(name) && m.getParameterCount() == args.length).findFirst().orElseThrow();
            method.setAccessible(true); return method.invoke(target, args);
        } catch (ReflectiveOperationException ex) { throw new IllegalStateException(ex); }
    }
    private static <T> T edt(java.util.concurrent.Callable<T> action) throws Exception {
        var task = new java.util.concurrent.FutureTask<>(action); SwingUtilities.invokeAndWait(task); return task.get();
    }
    private static void await(java.util.concurrent.Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        while (System.nanoTime() < deadline) { if (edt(condition)) return; Thread.sleep(20); }
        fail("界面状态没有在期限内到达预期");
    }
}
