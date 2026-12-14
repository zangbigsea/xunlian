package io.github.xunlian.ui;

import io.github.xunlian.model.LinkRecord;
import java.awt.Point;
import java.util.ArrayList;
import java.util.List;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * 验证统一结果右键菜单按排序及筛选后的点击行执行操作，并遵守扫描期间的人工处理限制。
 *
 * @author zanghaibin
 */
public class ResultContextMenuTest {
    @Test public void targetsClickedRecordAfterSortingAndFilteringAndHonorsBusyState() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            LinkRecord first = new LinkRecord("https://alpha.test/page", true);
            first.addSource("https://alpha.test/z"); first.addSource("https://alpha.test/a");
            LinkRecord second = new LinkRecord("https://beta.test/page", true);
            List<LinkRecord> records = List.of(first, second);
            DefaultTableModel model = new DefaultTableModel(new Object[][] {{first.url, ""}, {second.url, ""}}, new String[] {"链接", "操作"});
            JTable table = new JTable(model); table.setRowHeight(34);
            TableRowSorter<DefaultTableModel> sorter = new TableRowSorter<>(model);
            table.setRowSorter(sorter); sorter.toggleSortOrder(0); sorter.toggleSortOrder(0);
            List<String> opened = new ArrayList<>(), copied = new ArrayList<>();
            List<LinkRecord> reviewed = new ArrayList<>();
            boolean[] allowed = {false};
            ResultDetailsPane pane = new ResultDetailsPane(table, 1, records::get, row -> records.get(row).url);
            pane.configureReview(row -> allowed[0], row -> reviewed.add(records.get(row)));
            ResultContextMenu context = new ResultContextMenu(table, records::get, () -> allowed[0], reviewed::add, opened::add, copied::add);
            JPanel actions = (JPanel)table.prepareRenderer(table.getCellRenderer(0, 1), 0, 1);
            assertEquals(2, actions.getComponentCount());
            assertEquals("查看详情", ((JButton)actions.getComponent(0)).getText());
            assertEquals("人工处理", ((JButton)actions.getComponent(1)).getText());
            table.setRowSelectionInterval(1, 1);
            JPopupMenu menu = context.menuAt(new Point(5, 5));
            assertEquals(0, table.getSelectedRow());
            assertFalse(item(menu, "人工处理（确认 / 误报 / 忽略 / 撤销）…").isEnabled());
            item(menu, "在浏览器中打开链接").doClick();
            item(menu, "复制链接").doClick();
            assertEquals(List.of(second.url), opened);
            assertEquals(List.of(second.url), copied);
            assertFalse(item(menu, "复制所有来源页面").isEnabled());
            allowed[0] = true;
            sorter.setRowFilter(RowFilter.regexFilter("alpha", 0));
            menu = context.menuAt(new Point(5, 5));
            item(menu, "打开来源页面").doClick();
            item(menu, "复制所有来源页面").doClick();
            item(menu, "人工处理（确认 / 误报 / 忽略 / 撤销）…").doClick();
            assertEquals("https://alpha.test/a", opened.get(1));
            assertEquals("https://alpha.test/a\nhttps://alpha.test/z", copied.get(1));
            assertEquals(List.of(first), reviewed);
            allowed[0] = false;
            item(menu, "人工处理（确认 / 误报 / 忽略 / 撤销）…").doClick();
            assertEquals("菜单打开后开始扫描，也不能执行人工处理", 1, reviewed.size());
            assertNull(context.menuAt(new Point(5, 500)));
            assertEquals(0, table.getSelectedRow());
        });
    }

    private static JMenuItem item(JPopupMenu menu, String text) {
        for (java.awt.Component component : menu.getComponents())
            if (component instanceof JMenuItem item && text.equals(item.getText())) return item;
        throw new AssertionError("菜单项不存在：" + text);
    }
}
