package io.github.xunlian.ui;

import io.github.xunlian.config.TextDetectionConfig;
import io.github.xunlian.model.*;
import io.github.xunlian.storage.*;
import io.github.xunlian.text.TextDetectionEngine;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.List;
import javax.swing.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * 验证校对表格可见、来源过滤、详情定位及人工复核持久化，并渲染真实 Swing 布局供检查。
 *
 * @author zanghaibin
 */
public class TextResultsPanelTest {
    @Test public void templateGroupingKeepsAllEvidenceAndSupportsIndividualView() throws Exception {
        var database = new AppDatabase(folder.getRoot().toPath().resolve("template-groups"));
        SwingUtilities.invokeAndWait(() -> {
            var panel = new TextResultsPanel(url -> {}, new TextReviewStore(database));
            List<LinkRecord> records = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                var record = new LinkRecord("example.test", "https://example.test/" + i, true);
                record.textScan = new io.github.xunlian.model.TextScan(); record.textScan.policy = "same-policy";
                record.textScan.add(new io.github.xunlian.model.TextScan.Finding("error", "general", "标识", "标志",
                        "旧依据", "政府网站标识码", "HTTP / html > body > div." + (i < 2 ? "footer" : "main") + " > p", i, "词库"));
                records.add(record);
            }
            panel.refresh(records);
            JTable table = find(panel, JTable.class).get(0);
            assertEquals(2, table.getRowCount());
            assertEquals("公共模板 · 2 页", table.getValueAt(0, 8));
            JCheckBox aggregate = find(panel, JCheckBox.class).stream()
                    .filter(c -> "合并公共模板".equals(c.getText())).findFirst().orElseThrow();
            aggregate.doClick(); assertEquals(3, table.getRowCount());
            assertEquals(1, records.get(1).textScan.findings().get(0).offset());
        });
    }
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));

    /** 注入独立临时数据库的词库面板，避免测试读写真实本地库。 */
    private TextDetectionSettingsPanel dictionaryPanel(String name) {
        return new TextDetectionSettingsPanel(new DetectWordStore(
                new AppDatabase(folder.getRoot().toPath().resolve(name))), true);
    }

    @Test public void displaysReadableFindingCategoryAndSeverityWithoutChangingEvidence() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var panel = new TextResultsPanel(url -> {}, new TextReviewStore(new AppDatabase(folder.getRoot().toPath().resolve("labels"))));
            var record = new LinkRecord("example.test", "https://example.test/", true);
            var config = new TextDetectionConfig(); config.dictionaryEnabled = true;
            config.rulesCsv = "错词,black,sensitive,正词,建议说明,grave\n";
            record.textScan = new TextDetectionEngine(config).inspect("<p>错词</p>", record.url, "HTTP", false);
            panel.refresh(List.of(record));
            var table = find(panel, JTable.class).get(0);
            assertEquals("敏感词", table.getValueAt(0, 1)); assertEquals("严重", table.getValueAt(0, 2));
            assertEquals("sensitive", record.textScan.findings().get(0).category());
            assertEquals("grave", record.textScan.findings().get(0).severity());
            find(panel, JTextField.class).get(0).setText("敏感词"); assertEquals(1, table.getRowCount());
            find(panel, ResultDetailsPane.class).get(0).showRow(0);
            assertTrue(find(panel, JTextArea.class).get(0).getText().contains("类别：敏感词 / 严重"));
        });
    }

    @Test public void searchesAllPagesAndKeepsEditsAndDeletesMappedToFullDictionary() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            UiTheme.install();
            var panel = dictionaryPanel("dictionary-paging");
            var table = find(panel, JTable.class).get(0);
            assertEquals(50, table.getRowCount());
            var next = find(panel, JButton.class).stream().filter(b -> "下一页".equals(b.getText())).findFirst().orElseThrow();
            next.doClick();
            String word = table.getValueAt(0, 0).toString();
            table.setValueAt("分页编辑", 0, 4);
            assertEquals("分页编辑", io.github.xunlian.text.WordDictionary.parse(panel.config().rulesCsv).get(50).description());
            var search = find(panel, JTextField.class).stream().filter(f -> String.valueOf(f.getClientProperty("JTextField.placeholderText")).startsWith("搜索关键字")).findFirst().orElseThrow();
            // 关键字与类型筛选不实时查询，点击“查询”按钮后才生效
            var query = find(panel, JButton.class).stream().filter(b -> "查询".equals(b.getText())).findFirst().orElseThrow();
            search.setText("分页编辑"); query.doClick();
            assertEquals(1, table.getRowCount()); assertEquals(word, table.getValueAt(0, 0));
            assertFalse(next.isEnabled());
            table.setRowSelectionInterval(0, 0);
            find(panel, JButton.class).stream().filter(b -> "删除所选".equals(b.getText())).findFirst().orElseThrow().doClick();
            search.setText("不存在的搜索内容"); query.doClick(); assertEquals(0, table.getRowCount());
            assertEquals(3852, io.github.xunlian.text.WordDictionary.parse(panel.config().rulesCsv).size());
            search.setText(""); query.doClick(); assertEquals(50, table.getRowCount());
            var type = find(panel, JComboBox.class).stream().filter(c -> c.getItemCount() == 3 && "全部类型".equals(c.getItemAt(0))).findFirst().orElseThrow();
            type.setSelectedItem("白名单"); query.doClick(); assertEquals(10, table.getRowCount());
            assertEquals(3852, io.github.xunlian.text.WordDictionary.parse(panel.config().rulesCsv).size());
            var size = find(panel, JComboBox.class).stream().filter(c -> Integer.valueOf(20).equals(c.getItemAt(0))).findFirst().orElseThrow();
            type.setSelectedIndex(0); query.doClick(); size.setSelectedItem(20); assertEquals(20, table.getRowCount());
        });
    }

    @Test public void combinesModesAndEditsStructuredDictionary() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            UiTheme.install();
            var panel = dictionaryPanel("dictionary-modes");
            var modes = find(panel, JCheckBox.class);
            modes.stream().filter(b -> b.getText().equals("词库检测")).findFirst().orElseThrow().doClick();
            assertTrue(panel.config().dictionaryEnabled); assertFalse(panel.config().modelEnabled);
            var table = find(panel, JTable.class).get(0);
            assertEquals(50, table.getRowCount()); assertEquals(7, table.getColumnCount());
            assertEquals("关键字", table.getColumnName(0));
            assertEquals("问题词", ((JLabel) table.prepareRenderer(table.getCellRenderer(0, 1), 0, 1)).getText());
            assertTrue(table.editCellAt(0, 1));
            ((JComboBox<?>) table.getEditorComponent()).setSelectedItem("白名单");
            if (table.isEditing()) table.getCellEditor().stopCellEditing();
            assertEquals("red", io.github.xunlian.text.WordDictionary.parse(panel.config().rulesCsv).get(0).detectType());
            table.setValueAt("修改后的说明", 0, 4);
            assertEquals("修改后的说明", io.github.xunlian.text.WordDictionary.parse(panel.config().rulesCsv).get(0).description());
            modes.stream().filter(b -> b.getText().equals("模型检测")).findFirst().orElseThrow().doClick();
            assertEquals(2, modes.stream().filter(AbstractButton::isSelected).count());
            assertEquals(2, find(panel, JTabbedPane.class).get(0).getTabCount());
            modes.forEach(AbstractButton::doClick);
            assertFalse(panel.config().enabled());
            modes.stream().filter(b -> b.getText().equals("词库检测")).findFirst().orElseThrow().doClick();
            panel.setSize(1280, 650); panel.addNotify(); layout(panel);
            BufferedImage image = new BufferedImage(1280, 650, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = image.createGraphics(); panel.printAll(graphics); graphics.dispose();
            try { javax.imageio.ImageIO.write(image, "png", new java.io.File("target/dictionary-settings-preview.png")); }
            catch (java.io.IOException ex) { throw new AssertionError(ex); }
            panel.removeNotify();
        });
    }

    @Test public void settingsStayAtTopWithBoundedFieldsAndFiltersShareHeight() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            UiTheme.install();
            var settings = new CrawlSettingsPanel(false, new DetectWordStore(
                    new AppDatabase(folder.getRoot().toPath().resolve("settings-layout-words"))));
            settings.setSize(1900, 850); settings.addNotify(); layout(settings);
            var tabs = find(settings, JTabbedPane.class).get(0);
            JSpinner spinner = find((Container) tabs.getComponentAt(0), JSpinner.class).get(0);
            assertTrue(SwingUtilities.convertPoint(spinner, 0, 0, tabs).y < 100);
            assertEquals(160, spinner.getWidth());
            assertEquals(34, spinner.getHeight());
            BufferedImage image = new BufferedImage(1900, 850, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = image.createGraphics(); settings.printAll(graphics); graphics.dispose();
            try { javax.imageio.ImageIO.write(image, "png", new java.io.File("target/settings-layout-preview.png")); }
            catch (java.io.IOException ex) { throw new AssertionError(ex); }
            settings.removeNotify();
            var results = new DetectionResultsPanel(new JPanel());
            results.setSize(1280, 650); results.addNotify();
            selectMetric(results, "敏感信息"); layout(results);
            for (JComboBox<?> combo : find(results, JComboBox.class))
                assertEquals(34, combo.getHeight());
            selectMetric(results, "错敏词"); layout(results);
            for (JComboBox<?> combo : find(results, JComboBox.class))
                assertEquals(34, combo.getHeight());
            results.removeNotify();
        });
    }

    @Test public void usesSharedResultCardAndFillsAvailableTableWidth() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            UiTheme.install();
            var panel = new TextResultsPanel(url -> {}, new TextReviewStore(
                    new AppDatabase(folder.getRoot().toPath().resolve("layout"))));
            panel.setSize(1280, 650); panel.addNotify(); layout(panel);
            JTable table = find(panel, JTable.class).get(0);
            assertTrue(find(panel, JLabel.class).stream().anyMatch(label -> "错敏词".equals(label.getText())));
            assertEquals(34, table.getRowHeight());
            assertEquals(JTable.AUTO_RESIZE_ALL_COLUMNS, table.getAutoResizeMode());
            assertEquals(((JViewport) table.getParent()).getWidth(), table.getWidth());
            assertTrue(table.getX() == 0);
            assertEquals(2, find(panel, JComboBox.class).size());
            BufferedImage image = new BufferedImage(1280, 650, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = image.createGraphics(); panel.printAll(graphics); graphics.dispose();
            try { javax.imageio.ImageIO.write(image, "png", new java.io.File("target/text-results-style-preview.png")); }
            catch (java.io.IOException ex) { throw new AssertionError(ex); }
            panel.removeNotify();
        });
    }

    @Test public void rendersDetailsFiltersAndPersistsPerFindingReview() throws Exception {
        var store = new TextReviewStore(new AppDatabase(folder.getRoot().toPath().resolve("ui")));
        SwingUtilities.invokeAndWait(() -> {
            UiTheme.install(); var config = new TextDetectionConfig(); config.dictionaryEnabled = true;
            config.rulesCsv = "再接再励,再接再厉,错别字,提示,\n";
            LinkRecord r = new LinkRecord("example.test", "https://example.test/news", true);
            r.level = LinkRecord.Level.OK; r.status = 200; r.textDetectionEnabled = true;
            r.textScan = new TextDetectionEngine(config).inspect("<p>我们将再接再励，做好工作。</p>", r.url, "HTTP", false);
            List<String> opened = new ArrayList<>(); TextResultsPanel panel = new TextResultsPanel(opened::add, store);
            panel.configureReview(() -> true); panel.refresh(List.of(r));
            JTable table = find(panel, JTable.class).get(0); assertEquals(1, table.getRowCount());
            assertTrue(SwingUtilities.isDescendingFrom(table, panel));
            table.setRowSelectionInterval(0, 0);
            assertEquals(2, ((JPanel)table.prepareRenderer(table.getCellRenderer(0, 9), 0, 9)).getComponentCount());
            JPopupMenu menu = panel.contextMenu(0);
            ((JMenuItem)menu.getComponent(0)).doClick();
            assertEquals(List.of(r.url), opened);
            var doubleClick = new java.awt.event.MouseEvent(table, java.awt.event.MouseEvent.MOUSE_CLICKED,
                    System.currentTimeMillis(), 0, 5, 5, 2, false, java.awt.event.MouseEvent.BUTTON1);
            for (var listener : table.getMouseListeners()) listener.mouseClicked(doubleClick);
            assertEquals(List.of(r.url, r.url), opened);
            assertTrue(table.editCellAt(0, 9));
            assertTrue(find((Container) table.getEditorComponent(), JButton.class).stream()
                    .anyMatch(b -> b.getText().equals("人工处理")));
            table.getCellEditor().stopCellEditing();
            ((JMenuItem)panel.reviewMenu(0).getComponent(0)).doClick();
            assertEquals("确认问题", table.getValueAt(0, 7));
            var filter = find(panel, JComboBox.class).get(1); filter.setSelectedItem("模型"); assertEquals(0, table.getRowCount());
            filter.setSelectedItem("全部来源"); assertEquals(1, table.getRowCount());
            ResultDetailsPane details = find(panel, ResultDetailsPane.class).get(0); details.showRow(0);
            assertTrue(find(details, JTextArea.class).get(0).getText().contains("再接再厉"));
            panel.setSize(1280, 650); panel.addNotify(); layout(panel); details.setDividerLocation(860); layout(panel);
            BufferedImage image = new BufferedImage(1280, 650, BufferedImage.TYPE_INT_RGB); Graphics2D graphics = image.createGraphics();
            panel.printAll(graphics); graphics.dispose();
            try { javax.imageio.ImageIO.write(image, "png", new java.io.File("target/text-results-preview.png")); }
            catch (java.io.IOException ex) { throw new RuntimeException(ex); }
            var settings = new TextDetectionSettingsPanel(new DetectWordStore(
                    new AppDatabase(folder.getRoot().toPath().resolve("text-settings-words"))), false);
            settings.loadFrom(config);
            assertTrue(settings.config().dictionaryEnabled); settings.setSize(780, 440); layout(settings);
            BufferedImage settingsImage = new BufferedImage(780, 440, BufferedImage.TYPE_INT_RGB); graphics = settingsImage.createGraphics();
            settings.printAll(graphics); graphics.dispose();
            try { javax.imageio.ImageIO.write(settingsImage, "png", new java.io.File("target/text-settings-preview.png")); }
            catch (java.io.IOException ex) { throw new RuntimeException(ex); }
        });
    }
    private static void selectMetric(Container root, String title) {
        find(root, JButton.class).stream()
                .filter(button -> ("查看" + title + "明细").equals(button.getToolTipText()))
                .findFirst().orElseThrow().doClick();
    }

    private static void layout(Container container) {
        container.doLayout(); for (Component child : container.getComponents()) if (child instanceof Container nested) layout(nested);
    }
    private static <T> List<T> find(Container container, Class<T> type) {
        List<T> result = new ArrayList<>();
        for (Component child : container.getComponents()) {
            if (type.isInstance(child)) result.add(type.cast(child));
            if (child instanceof Container nested) result.addAll(find(nested, type));
        }
        return result;
    }
}
