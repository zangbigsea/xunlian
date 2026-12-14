package io.github.xunlian.ui;

import static org.junit.Assert.*;

import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.storage.AppDatabase;
import io.github.xunlian.storage.ScanHistoryStore;
import io.github.xunlian.storage.*;

import org.junit.*;
import org.junit.rules.TemporaryFolder;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import javax.swing.*;

/**
 * 验证历史界面异步加载、只读详情、组合筛选和排序后的来源对应关系，并渲染界面供检查。
 *
 * @author zanghaibin
 */
public class HistoryPanelTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));

    private static <T extends Component> List<T> find(Component root, Class<T> type) {
        List<T> found = new ArrayList<>();
        if (type.isInstance(root)) found.add(type.cast(root));
        if (root instanceof Container container)
            for (var child : container.getComponents()) found.addAll(find(child, type));
        return found;
    }

    @Test public void comparisonRequiresMatchingSitesOrStableTaskIdentity() throws Exception {
        var store = new ScanHistoryStore(new AppDatabase(folder.getRoot().toPath().resolve("scope/history")));
        String first = store.start("第一次", "手动检测");
        String second = store.start("第二次", "手动检测");
        var a = new Crawler.Summary(); a.startUrl = "https://a.test/"; a.finished = true;
        var b = new Crawler.Summary(); b.startUrl = "https://b.test/"; b.finished = true;
        store.save(first, List.of(a, b), List.of(), false);
        store.save(second, List.of(b, a), List.of(), false);
        var left = store.entry(first); var right = store.entry(second);
        var scopes = store.comparisonScopes(List.of(left, right));
        assertNull(HistoryPanel.comparisonReason(left, right, scopes.get(first), scopes.get(second)));
        assertNotNull(HistoryPanel.comparisonReason(left, left, scopes.get(first), scopes.get(first)));
        assertNotNull(HistoryPanel.comparisonReason(left, right, scopes.get(first),
                new ScanHistoryStore.ComparisonScope(null, java.util.Set.of("https://other.test/"))));
        String t1 = store.start("同名任务", "定时检测", "task-1");
        String t2 = store.start("改名任务", "定时检测", "task-1");
        String t3 = store.start("同名任务", "定时检测", "task-2");
        for (String id : List.of(t1, t2, t3)) store.save(id, List.of(a), List.of(), false);
        var e1 = store.entry(t1); var e2 = store.entry(t2); var e3 = store.entry(t3);
        var tasks = store.comparisonScopes(List.of(e1, e2, e3));
        assertNull(HistoryPanel.comparisonReason(e1, e2, tasks.get(t1), tasks.get(t2)));
        assertNotNull(HistoryPanel.comparisonReason(e1, e3, tasks.get(t1), tasks.get(t3)));
        assertNotNull(HistoryPanel.comparisonReason(e1, e2,
                new ScanHistoryStore.ComparisonScope(null, java.util.Set.of()), tasks.get(t2)));
        SwingUtilities.invokeAndWait(() -> {
            try {
                HistoryPanel panel = new HistoryPanel(store);
                var baseline = HistoryPanel.class.getDeclaredField("comparisonBaseline"); baseline.setAccessible(true); baseline.set(panel, left);
                var update = HistoryPanel.class.getDeclaredMethod("updateBaseline"); update.setAccessible(true); update.invoke(panel);
                JLabel label = find(panel, JLabel.class).stream().filter(l -> l.getText() != null && l.getText().startsWith("基准：")).findFirst().orElseThrow();
                assertTrue(label.getText().contains("第一次"));
                assertFalse(label.getText().contains(first));
                JButton clear = find(panel, JButton.class).stream().filter(button -> "清除基准".equals(button.getText())).findFirst().orElseThrow();
                assertTrue(clear.isVisible()); clear.doClick(); assertNull(baseline.get(panel)); assertFalse(clear.isVisible());
            } catch (ReflectiveOperationException ex) { throw new RuntimeException(ex); }
        });
    }

    @Test
    public void singleDeleteRemovesSelectedRowClearsBaselineAndRespectsBusyAndActiveState() throws Exception {
        var store = new ScanHistoryStore(new AppDatabase(folder.getRoot().toPath().resolve("delete-ui/history")));
        String first = store.start("历史一", "手动检测");
        store.save(first, List.of(), List.of(), false);
        String second = store.start("历史二", "手动检测");
        store.save(second, List.of(), List.of(), false);
        String active = store.start("进行中任务", "手动检测");

        HistoryPanel[] panel = new HistoryPanel[1];
        JTable[] table = new JTable[1];
        SwingUtilities.invokeAndWait(() -> {
            UiTheme.install();
            panel[0] = new HistoryPanel(store);
            table[0] = find(panel[0], JTable.class).get(0);
        });
        waitUntilRowCount(table[0], 3);

        SwingUtilities.invokeAndWait(() -> {
            JTable history = table[0];
            int actionCol = history.getColumnModel().getColumnIndex("操作");
            int activeRow = rowByName(history, "进行中任务");
            int firstRow = rowByName(history, "历史一");
            Container activeOps = (Container) history.prepareRenderer(
                    history.getCellRenderer(activeRow, actionCol), activeRow, actionCol);
            JButton activeDelete = find(activeOps, JButton.class).stream()
                    .filter(b -> "删除".equals(b.getText())).findFirst().orElseThrow();
            assertFalse(activeDelete.isEnabled());

            Container firstOps = (Container) history.prepareRenderer(
                    history.getCellRenderer(firstRow, actionCol), firstRow, actionCol);
            JButton firstDelete = find(firstOps, JButton.class).stream()
                    .filter(b -> "删除".equals(b.getText())).findFirst().orElseThrow();
            assertTrue(firstDelete.isEnabled());

            panel[0].setApplicationBusy(true);
            history.prepareRenderer(history.getCellRenderer(firstRow, actionCol), firstRow, actionCol);
            assertFalse(firstDelete.isEnabled());
            panel[0].setApplicationBusy(false);
            history.prepareRenderer(history.getCellRenderer(firstRow, actionCol), firstRow, actionCol);
            assertTrue(firstDelete.isEnabled());

            // 将“历史一”设为基准
            assertTrue(history.editCellAt(firstRow, actionCol));
            find(history.getEditorComponent(), JButton.class).stream()
                    .filter(b -> "设为基准".equals(b.getText())).findFirst().orElseThrow().doClick();

            // 取消删除时保留记录与基准
            panel[0].confirmDelete = entry -> false;
            assertTrue(history.editCellAt(firstRow, actionCol));
            find(history.getEditorComponent(), JButton.class).stream()
                    .filter(b -> "删除".equals(b.getText())).findFirst().orElseThrow().doClick();
        });
        waitUntilRowCount(table[0], 3);
        assertNotNull(store.entry(first));

        // 确认删除后仅删除“历史一”，并自动清空对比基准
        SwingUtilities.invokeAndWait(() -> {
            JTable history = table[0];
            int actionCol = history.getColumnModel().getColumnIndex("操作");
            int firstRow = rowByName(history, "历史一");
            panel[0].confirmDelete = entry -> true;
            assertTrue(history.editCellAt(firstRow, actionCol));
            find(history.getEditorComponent(), JButton.class).stream()
                    .filter(b -> "删除".equals(b.getText())).findFirst().orElseThrow().doClick();
        });
        waitUntilRowCount(table[0], 2);

        assertThrows(java.io.IOException.class, () -> store.entry(first));
        assertNotNull(store.entry(second));
        assertNotNull(store.entry(active));
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(-1, rowByName(table[0], "历史一"));
            assertTrue(rowByName(table[0], "历史二") >= 0);
            JButton clearBaseline = find(panel[0], JButton.class).stream()
                    .filter(b -> "清除基准".equals(b.getText())).findFirst().orElseThrow();
            assertFalse(clearBaseline.isVisible());
        });
    }

    private static void waitUntilRowCount(JTable table, int expected) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        int[] count = {-1};
        while (System.nanoTime() < until) {
            SwingUtilities.invokeAndWait(() -> count[0] = table.getRowCount());
            if (count[0] == expected) return;
            Thread.sleep(20);
        }
        assertEquals(expected, count[0]);
    }

    private static int rowByName(JTable table, String name) {
        for (int i = 0; i < table.getRowCount(); i++)
            if (name.equals(table.getValueAt(i, 1))) return i;
        return -1;
    }

    @Test
    public void loadsHistoryAndFiltersDetailsWithoutChangingStoredResults() throws Exception {
        var store =
                new ScanHistoryStore(
                        new AppDatabase(folder.getRoot().toPath().resolve("ui/history")));
        String id = store.start("网站巡检", "手动检测");
        var summary = new Crawler.Summary();
        summary.site = "alpha.test";
        summary.startUrl = "https://alpha.test/";
        summary.checked = 2;
        summary.broken = 1;
        summary.finished = true;
        var broken = new LinkRecord("alpha.test", "https://alpha.test/missing", true);
        broken.level = LinkRecord.Level.BROKEN;
        broken.status = 404;
        broken.error = "页面不存在";
        broken.addSource("https://alpha.test/source");
        var ok = new LinkRecord("beta.test", "https://beta.test/", false);
        ok.level = LinkRecord.Level.OK;
        ok.status = 200;
        ok.error = "正常";
        store.save(id, List.of(summary), List.of(broken, ok), false);
        CountDownLatch loaded = new CountDownLatch(1);
        HistoryPanel[] panel = new HistoryPanel[1];
        SwingUtilities.invokeAndWait(
                () -> {
                    UiTheme.install();
                    panel[0] = new HistoryPanel(store);
                    JTable table = find(panel[0], JTable.class).get(0);
                    table.getModel()
                            .addTableModelListener(
                                    e -> {
                                        if (table.getRowCount() == 1) loaded.countDown();
                                    });
                });
        assertTrue("历史列表应异步加载", loaded.await(20, TimeUnit.SECONDS));
        var snapshot = store.load(id);
        var entry = store.list(0, 1).get(0);
        SwingUtilities.invokeAndWait(
                () -> {
                    JTable history = find(panel[0], JTable.class).get(0);
                    assertEquals("网站巡检", history.getValueAt(0, 1));
                    assertEquals("敏感信息", history.getColumnName(7));
                    assertEquals("错敏词", history.getColumnName(8));
                    assertEquals(0, history.getValueAt(0, 7));
                    assertEquals(0, history.getValueAt(0, 8));
                    assertEquals(Integer.class, history.getColumnClass(7));
                    assertEquals(Integer.class, history.getColumnClass(8));
                    assertTrue(find(panel[0], JButton.class).stream()
                            .anyMatch(button -> "清除历史数据".equals(button.getText())));
                    var header = history.getTableHeader();
                    Rectangle headerCell = header.getHeaderRect(3);
                    String headerTip = header.getToolTipText(new java.awt.event.MouseEvent(
                            header, java.awt.event.MouseEvent.MOUSE_MOVED, 0, 0,
                            headerCell.x + 2, headerCell.y + 2, 0, false));
                    assertTrue(headerTip.contains("部分完成"));
                    assertTrue(headerTip.contains("异常中断"));
                    assertNull(history.getColumnModel().getColumn(3).getHeaderRenderer());
                    assertFalse(find(panel[0], JButton.class).stream()
                            .anyMatch(button -> button.getText().startsWith("状态说明")));
                    List<String> details = new ArrayList<>();
                    JPanel view = panel[0].buildSnapshotView(entry, snapshot, details::add);
                    JTable table = find(view, JTable.class).get(0);
                    assertEquals(2, table.getRowCount());
                    assertFalse(table.isCellEditable(0, 0));
                    JTextField search = find(view, JTextField.class).get(0);
                    search.setText("missing");
                    assertEquals(1, table.getRowCount());
                    table.setRowSelectionInterval(0, 0);
                    assertEquals(34, table.getRowHeight());
                    ResultDetailsPane detailPane = find(view, ResultDetailsPane.class).get(0);
                    assertNull(detailPane.getRightComponent());
                    assertTrue(table.editCellAt(0, 7));
                    find(table.getEditorComponent(), JButton.class).stream()
                            .filter(button -> "查看详情".equals(button.getText())).findFirst().orElseThrow().doClick();
                    assertNotNull(detailPane.getRightComponent());
                    assertTrue(details.get(0).contains("https://alpha.test/source"));
                    var combos = find(view, JComboBox.class);
                    combos.get(0).setSelectedItem("beta.test");
                    assertEquals(0, table.getRowCount());
                    search.setText("");
                    assertEquals(1, table.getRowCount());
                    combos.get(1).setSelectedItem("失效");
                    assertEquals(0, table.getRowCount());
                    combos.get(0).setSelectedIndex(0);
                    assertEquals(1, table.getRowCount());
                    combos.get(1).setSelectedIndex(0);
                    table.getRowSorter().toggleSortOrder(3);
                    assertEquals(200, table.getValueAt(0, 3));
                    view.setSize(1100, 720);
                    view.addNotify();
                    layout(view);
                    BufferedImage image = new BufferedImage(1100, 720, BufferedImage.TYPE_INT_RGB);
                    Graphics2D g = image.createGraphics();
                    view.printAll(g);
                    g.dispose();
                    try {
                        javax.imageio.ImageIO.write(
                                image, "png", new java.io.File("target/history-preview.png"));
                    } catch (java.io.IOException ex) {
                        throw new AssertionError(ex);
                    }
                    view.removeNotify();
                });
        assertEquals(2, store.load(id).records().size());
    }

    private static void layout(Container container) {
        container.doLayout();
        for (var child : container.getComponents())
            if (child instanceof Container nested) layout(nested);
    }
}
