package io.github.xunlian.ui;

import io.github.xunlian.storage.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;
import javax.swing.*;
import java.awt.*;

/**
 * 验证历史恢复入口在忙碌状态下禁用，并说明暂停与可恢复中断的区别。
 *
 * @author zanghaibin
 */
public class CheckpointControlsTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));
    @Test public void recoveryButtonRespectsBusyStateAndStatusHelp() throws Exception {
        AppDatabase database = new AppDatabase(folder.getRoot().toPath().resolve("controls"));
        ScanHistoryStore store = new ScanHistoryStore(database);
        String id = store.start("fixture", "manual"); store.save(id, java.util.List.of(), java.util.List.of(), false);
        try (var connection = database.open(); var statement = connection.prepareStatement("UPDATE scan_run SET state=? WHERE id=?")) {
            statement.setString(1, "已暂停"); statement.setString(2, id); statement.executeUpdate();
        }
        HistoryPanel[] history = new HistoryPanel[1];
        java.util.concurrent.atomic.AtomicInteger resumed = new java.util.concurrent.atomic.AtomicInteger();
        JTable[] table = new JTable[1];
        SwingUtilities.invokeAndWait(() -> {
            HistoryPanel panel = new HistoryPanel(store); history[0] = panel; table[0] = findTable(panel);
            panel.onResume(entry -> resumed.incrementAndGet());
            panel.setApplicationBusy(true);
            var header = table[0].getTableHeader(); Rectangle cell = header.getHeaderRect(3);
            String tip = header.getToolTipText(new java.awt.event.MouseEvent(header, java.awt.event.MouseEvent.MOUSE_MOVED,
                    System.currentTimeMillis(), 0, cell.x + cell.width / 2, 10, 0, false));
            assertTrue(tip.contains("已暂停")); assertTrue(tip.contains("恢复扫描"));
        });
        long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        boolean[] loaded = {false};
        while (!loaded[0] && System.nanoTime() < until) {
            SwingUtilities.invokeAndWait(() -> loaded[0] = table[0].getRowCount() == 1); Thread.sleep(20);
        }
        assertTrue(loaded[0]);
        SwingUtilities.invokeAndWait(() -> {
            JTable source = table[0];
            int actionColumn = source.getColumnModel().getColumnIndex("操作");
            Container operations = (Container) source.prepareRenderer(source.getCellRenderer(0, actionColumn), 0, actionColumn);
            JButton resume = findButton(operations, "恢复扫描");
            assertNotNull(resume); assertTrue(resume.isVisible()); assertFalse(resume.isEnabled());
            history[0].setApplicationBusy(false);
            source.prepareRenderer(source.getCellRenderer(0, actionColumn), 0, actionColumn);
            assertTrue(resume.isEnabled());
            assertTrue(source.editCellAt(0, actionColumn));
            JButton editorResume = findButton((Container) source.getEditorComponent(), "恢复扫描");
            history[0].setApplicationBusy(true);
            editorResume.doClick();
            assertEquals("忙碌状态变化后不能通过旧编辑器恢复任务", 0, resumed.get());
        });
    }
    private JTable findTable(Container parent) {
        for (Component child : parent.getComponents()) {
            if (child instanceof JTable table) return table;
            if (child instanceof Container container) { JTable table = findTable(container); if (table != null) return table; }
        }
        return null;
    }
    private JButton findButton(Container parent, String label) {
        for (Component child : parent.getComponents()) {
            if (child instanceof JButton button && label.equals(button.getText())) return button;
            if (child instanceof Container container) { JButton button = findButton(container, label); if (button != null) return button; }
        }
        return null;
    }
}
