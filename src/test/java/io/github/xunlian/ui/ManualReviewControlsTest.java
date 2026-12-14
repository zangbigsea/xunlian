package io.github.xunlian.ui;

import io.github.xunlian.model.*;
import io.github.xunlian.storage.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;
import javax.swing.*;
import java.awt.*;
import java.util.List;

/**
 * 验证历史详情实际包含人工处理入口和独立列，并保留自动级别。
 *
 * @author zanghaibin
 */
public class ManualReviewControlsTest {
    @Test public void reviewFormUsesAlignedFieldsAndOptionalNotes() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            UiTheme.install();
            LinkRecord record = new LinkRecord("example.test", "https://example.test/protected", true);
            JComboBox<String> action = new JComboBox<>(new String[]{"已确认问题", "已标记误报", "已忽略", "撤销人工判断"});
            JComboBox<String> scope = new JComboBox<>(new String[]{"仅本次扫描", "同站点、同链接及请求方式的后续扫描"});
            JComboBox<String> expiry = new JComboBox<>(new String[]{"7 天", "30 天", "90 天", "长期（证据变化即失效）"});
            JTextArea note = new JTextArea();
            JPanel panel = ManualReviewDialog.buildForm(record, action, scope, expiry, note);
            action.setSelectedIndex(3); assertFalse(expiry.isEnabled());
            action.setSelectedIndex(0); assertTrue(expiry.isEnabled());
            assertEquals("", note.getText());
            panel.setSize(panel.getPreferredSize()); panel.addNotify(); layout(panel);
            var image = new java.awt.image.BufferedImage(panel.getWidth(), panel.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = image.createGraphics(); panel.printAll(graphics); graphics.dispose();
            try { javax.imageio.ImageIO.write(image, "png", new java.io.File("target/manual-review-form-preview.png")); }
            catch (java.io.IOException ex) { throw new RuntimeException(ex); }
            panel.removeNotify();
        });
    }

    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));
    @Test public void historyDisplaysReviewSeparatelyFromAutomaticEvidence() throws Exception {
        AppDatabase db = new AppDatabase(folder.getRoot().toPath().resolve("controls"));
        ScanHistoryStore store = new ScanHistoryStore(db);
        String id = store.start("fixture", "manual");
        LinkRecord record = new LinkRecord("example.test", "https://example.test/protected", true);
        record.level = LinkRecord.Level.WARN; record.status = 430; record.error = "原始 HTTP 430";
        store.save(id, List.of(), List.of(record), false);
        new ManualReviewStore(db).save(record, id, "已标记误报", "人工复核通过", 0, false);
        var snapshot = store.load(id); var entry = store.list(0, 1).get(0);
        SwingUtilities.invokeAndWait(() -> {
            java.util.List<String> details = new java.util.ArrayList<>();
            JPanel view = new HistoryPanel(store).buildSnapshotView(entry, snapshot, details::add);
            JTable table = (JTable) find(view, JTable.class, null);
            assertNull(find(view, JButton.class, "人工处理…"));
            assertEquals(8, table.getColumnCount());
            assertEquals("人工处理", table.getColumnName(6));
            assertEquals("已标记误报", table.getValueAt(0, 6));
            assertEquals("警告", table.getValueAt(0, 2));
            table.setRowSelectionInterval(0, 0);
            assertTrue(table.editCellAt(0, 7));
            Container actions = (Container) table.getEditorComponent();
            assertNotNull(find(actions, JButton.class, "人工处理"));
            ((JButton) find(actions, JButton.class, "查看详情")).doClick();
            assertTrue(details.get(0).contains("人工处理："));
            assertTrue(details.get(0).contains("原判断：已标记误报"));
            view.setSize(1300, 650); layout(view);
            var image = new java.awt.image.BufferedImage(1300, 650, java.awt.image.BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = image.createGraphics(); view.printAll(graphics); graphics.dispose();
            try { javax.imageio.ImageIO.write(image, "png", new java.io.File("target/phase4-history.png")); }
            catch (java.io.IOException ex) { throw new RuntimeException(ex); }
        });
    }
    private static void layout(Container root) {
        root.doLayout(); for (Component child : root.getComponents()) if (child instanceof Container c) layout(c);
    }
    private static Component find(Container root, Class<?> type, String text) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child) && (text == null || child instanceof JButton b && text.equals(b.getText()))) return child;
            if (child instanceof Container c) { Component found = find(c, type, text); if (found != null) return found; }
        }
        return null;
    }
}
