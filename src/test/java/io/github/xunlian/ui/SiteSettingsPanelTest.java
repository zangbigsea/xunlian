package io.github.xunlian.ui;

import io.github.xunlian.config.CrawlConfig;
import org.junit.Test;
import static org.junit.Assert.*;
import javax.swing.SwingUtilities;

/**
 * 验证独立设置表单往返保留路径、等待参数及浏览器程序位置。
 *
 * @author zanghaibin
 */
public class SiteSettingsPanelTest {
    @Test public void standaloneEditorPreservesRulesAndHiddenBrowserPaths() throws Exception {
        java.nio.file.Path wordsDirectory =
                java.nio.file.Files.createTempDirectory(java.nio.file.Path.of("target"), "site-words-");
        SwingUtilities.invokeAndWait(() -> {
            var wordStore = new io.github.xunlian.storage.DetectWordStore(
                    new io.github.xunlian.storage.AppDatabase(wordsDirectory));
            CrawlSettingsPanel panel = new CrawlSettingsPanel(false, wordStore);
            CrawlConfig source = new CrawlConfig(); source.forceRenderPaths = "^/news/";
            source.ignoredQueryParameters = "utm_source"; source.renderWaitMs = 12500;
            source.chromePath = "C:/test/chrome.exe"; source.chromeDriverPath = "C:/test/driver.exe";
            source.firefoxPath = "C:/test/firefox142/core/firefox.exe";
            source.geckoDriverPath = "C:/test/geckodriver.exe";
            panel.loadFrom(source); CrawlConfig result = new CrawlConfig(); panel.applyTo(result);
            assertEquals(source.forceRenderPaths, result.forceRenderPaths);
            assertEquals(source.ignoredQueryParameters, result.ignoredQueryParameters);
            assertEquals(source.firefoxPath, result.firefoxPath);
            assertEquals(source.geckoDriverPath, result.geckoDriverPath);
            assertEquals(source.firefoxPath, source.copyForSite("https://example.test/").firefoxPath);
            assertEquals(source.geckoDriverPath, source.copyForSite("https://example.test/").geckoDriverPath);
            assertEquals(source.chromePath, result.chromePath);
            assertEquals(source.chromeDriverPath, result.chromeDriverPath);
            assertEquals(12500, result.renderWaitMs);
            for (java.awt.Component child : panel.getComponents())
                if (child instanceof javax.swing.JTabbedPane tabs) tabs.setSelectedIndex(4);
            panel.setSize(850, 530); layout(panel);
            java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(850, 530, java.awt.image.BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = image.createGraphics(); panel.printAll(g); g.dispose();
            try {
                javax.imageio.ImageIO.write(image, "png", new java.io.File("target/phase2-settings.png"));
                for (java.awt.Component child : panel.getComponents())
                    if (child instanceof javax.swing.JTabbedPane tabs) tabs.setSelectedIndex(3);
                layout(panel);
                java.awt.Graphics2D exclusionsGraphics = image.createGraphics();
                panel.printAll(exclusionsGraphics); exclusionsGraphics.dispose();
                javax.imageio.ImageIO.write(image, "png", new java.io.File("target/exclude-settings-preview.png"));
            }
            catch (java.io.IOException ex) { throw new RuntimeException(ex); }
        });
    }
    @Test public void siteRowActionUsesSortedWebsiteAndSharedButtonStyle() throws Exception {
        java.nio.file.Path directory = java.nio.file.Files.createTempDirectory(java.nio.file.Path.of("target"), "site-ui-");
        String originalDirectory = System.getProperty("user.dir");
        try {
            System.setProperty("user.dir", directory.toAbsolutePath().toString());
            io.github.xunlian.storage.SiteEntry.saveDefault(java.util.List.of(
                    new io.github.xunlian.storage.SiteEntry("https://z.test/", "z@test.com", "Z"),
                    new io.github.xunlian.storage.SiteEntry("https://a.test/", "a@test.com", "A")));
            SwingUtilities.invokeAndWait(() -> {
                java.util.List<String> sent = new java.util.ArrayList<>();
                SiteManagerPanel panel = new SiteManagerPanel(sent::addAll);
                javax.swing.JTable table = findTable(panel);
                assertNotNull(table);
                table.getRowSorter().toggleSortOrder(0);
                assertFalse(table.getModel().isCellEditable(0, 0));
                assertTrue(table.editCellAt(0, 3));
                javax.swing.JPanel actions = (javax.swing.JPanel) table.getEditorComponent();
                javax.swing.JButton send = (javax.swing.JButton) actions.getComponent(2);
                assertEquals("borderless", send.getClientProperty("JButton.buttonType"));
                send.doClick();
                assertEquals(java.util.List.of("https://a.test/"), sent);
                assertFalse(table.isEditing());
                panel.setSize(1350, 650); layout(panel);
                java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(1350, 650, java.awt.image.BufferedImage.TYPE_INT_RGB);
                java.awt.Graphics2D graphics = image.createGraphics(); panel.printAll(graphics); graphics.dispose();
                try { javax.imageio.ImageIO.write(image, "png", new java.io.File("target/site-manager-preview.png")); }
                catch (java.io.IOException ex) { throw new RuntimeException(ex); }
            });
        } finally { System.setProperty("user.dir", originalDirectory); }
    }

    private static javax.swing.JTable findTable(java.awt.Container root) {
        for (java.awt.Component child : root.getComponents()) {
            if (child instanceof javax.swing.JTable table) return table;
            if (child instanceof java.awt.Container container) {
                javax.swing.JTable found = findTable(container);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void layout(java.awt.Container parent) {
        parent.doLayout(); for (java.awt.Component child : parent.getComponents())
            if (child instanceof java.awt.Container container) layout(container);
    }
}
