package io.github.xunlian.ui;

import io.github.xunlian.model.ContentScan;
import io.github.xunlian.model.LinkRecord;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import javax.swing.*;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * 验证固定概览、分类命中计数、独立筛选及实时刷新后的选择保持，并渲染实际 Swing 布局。
 *
 * @author zanghaibin
 */
public class DetectionResultsPanelTest {
    @Test public void separatesFindingsFromLinksAndKeepsOverviewVisible() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            UiTheme.install();
            LinkRecord first = sensitive("alpha.test", "https://alpha.test/news", "13800138000 11010519491231002X");
            LinkRecord second = sensitive("beta.test", "https://beta.test/contact", "13800138000");
            LinkRecord broken = new LinkRecord("alpha.test", "https://alpha.test/missing", true);
            broken.level = LinkRecord.Level.BROKEN; broken.status = 404;
            List<String> opened = new ArrayList<>(), details = new ArrayList<>();
            JPanel links = new JPanel();
            DetectionResultsPanel panel = new DetectionResultsPanel(links, opened::add, details::add);
            panel.refresh(List.of(first, second, broken));
            assertTrue(find(panel, JTabbedPane.class).isEmpty());
            assertTrue(links.isVisible());
            JLabel sensitiveCardTitle = find(panel, JLabel.class).stream()
                    .filter(label -> "敏感信息".equals(label.getText())).findFirst().orElseThrow();
            sensitiveCardTitle.dispatchEvent(new java.awt.event.MouseEvent(sensitiveCardTitle,
                    java.awt.event.MouseEvent.MOUSE_CLICKED, 0, 0, 1, 1, 1, false,
                    java.awt.event.MouseEvent.BUTTON1));
            assertFalse(links.isVisible());
            JTable table = find(panel, JTable.class).get(0);
            assertEquals(34, table.getRowHeight());
            ResultDetailsPane detailPane = find(panel, ResultDetailsPane.class).get(0);
            assertNull(detailPane.getRightComponent());
            assertTrue(find(panel, JTextArea.class).isEmpty());
            assertTrue(find(panel, JButton.class).stream().noneMatch(button -> "查看详情".equals(button.getText())));
            assertEquals(3, table.getRowCount());
            JComboBox<?> sites = find(panel, JComboBox.class).get(0);
            JComboBox<?> types = find(panel, JComboBox.class).get(1);
            sites.setSelectedItem("beta.test");
            assertEquals(1, table.getRowCount());
            table.setRowSelectionInterval(0, 0);
            panel.refresh(List.of(first, second, broken));
            assertFalse(links.isVisible());
            assertTrue(table.isVisible());
            assertEquals(0, table.getSelectedRow());
            assertTrue(table.editCellAt(0, 4));
            ((JButton) ((JPanel) table.getEditorComponent()).getComponent(0)).doClick();
            assertNotNull(detailPane.getRightComponent());
            assertTrue(details.get(0).contains(second.url));
            assertTrue(details.get(0).contains("138****8000"));
            assertFalse(details.get(0).contains("13800138000"));
            LinkRecord added = sensitive("gamma.test", "https://gamma.test/added", "13900139000");
            panel.refresh(List.of(first, second, broken, added));
            assertNotNull("扫描新增敏感命中不应收起已打开的详情", detailPane.getRightComponent());
            assertTrue(find(panel, JTextArea.class).get(0).getText().contains(second.url));
            panel.refresh(List.of(first, second, broken));
            assertNotNull(detailPane.getRightComponent());
            sites.setSelectedIndex(0); types.setSelectedItem("身份证号");
            assertEquals(1, table.getRowCount());
            find(panel, JTextField.class).get(0).setText("beta.test");
            assertEquals(0, table.getRowCount());
            find(panel, JTextField.class).get(0).setText(""); types.setSelectedIndex(0);
            panel.setSize(1100, 650); panel.setFocusCycleRoot(true); panel.addNotify(); layout(panel);
            table.getRowSorter().toggleSortOrder(3);
            table.getRowSorter().toggleSortOrder(3);
            Rectangle cell = table.getCellRect(0, 0, true);
            var click = new java.awt.event.MouseEvent(table, java.awt.event.MouseEvent.MOUSE_CLICKED,
                    System.currentTimeMillis(), 0, cell.x + 5, cell.y + 5, 0, 0, 2, false, java.awt.event.MouseEvent.BUTTON1);
            table.dispatchEvent(click);
            assertEquals(List.of(second.url), opened);
            assertTrue(table.editCellAt(0, 4));
            ((JButton) ((JPanel) table.getEditorComponent()).getComponent(0)).doClick();
            assertTrue(details.get(details.size() - 1).contains(second.url));
            Rectangle action = table.getCellRect(0, table.convertColumnIndexToView(4), true);
            table.dispatchEvent(new java.awt.event.MouseEvent(table, java.awt.event.MouseEvent.MOUSE_CLICKED,
                    System.currentTimeMillis(), 0, action.x + 5, action.y + 5, 0, 0, 2, false,
                    java.awt.event.MouseEvent.BUTTON1));
            assertEquals("双击操作列不应打开页面", List.of(second.url), opened);
            find(panel, JButton.class).stream().filter(button -> "收起详情".equals(button.getText())).findFirst().orElseThrow().doClick();
            assertNull(detailPane.getRightComponent());
            assertTrue(table.editCellAt(0, 4));
            ((JButton) ((JPanel) table.getEditorComponent()).getComponent(0)).doClick();
            BufferedImage image = new BufferedImage(1100, 650, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = image.createGraphics(); panel.printAll(graphics); graphics.dispose();
            try { javax.imageio.ImageIO.write(image, "png", new File("target/detection-results-preview.png")); }
            catch (Exception ex) { throw new AssertionError(ex); }
            panel.refresh(List.of());
            assertEquals(0, table.getRowCount());
            assertNull(detailPane.getRightComponent());
            assertEquals(1, sites.getItemCount());
            panel.removeNotify();
        });
    }

    @Test public void legacyContentWarningsDoNotHideAccessWarnings() {
        LinkRecord record = sensitive("alpha.test", "https://alpha.test/news", "13800138000");
        record.level = LinkRecord.Level.WARN;
        assertEquals(LinkRecord.Level.OK, record.linkLevel());
        record.error = "动态扫描未完成";
        assertEquals(LinkRecord.Level.WARN, record.linkLevel());
        assertTrue(record.resultReason().contains("动态扫描未完成"));
        assertFalse(record.resultReason().contains("手机号"));
    }

    private static LinkRecord sensitive(String site, String url, String text) {
        LinkRecord record = new LinkRecord(site, url, true);
        record.status = 200; record.level = LinkRecord.Level.OK; record.error = "正常";
        record.contentScan = new ContentScan(); record.contentScan.inspect(text, "HTTP 源码");
        return record;
    }
    private static void layout(Container container) {
        container.doLayout();
        for (Component child : container.getComponents()) if (child instanceof Container nested) layout(nested);
    }
    private static <T extends Component> List<T> find(Component root, Class<T> type) {
        List<T> found = new ArrayList<>();
        if (type.isInstance(root)) found.add(type.cast(root));
        if (root instanceof Container container)
            for (Component child : container.getComponents()) found.addAll(find(child, type));
        return found;
    }
}
