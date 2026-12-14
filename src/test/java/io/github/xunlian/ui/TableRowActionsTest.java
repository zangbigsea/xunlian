package io.github.xunlian.ui;

import java.util.ArrayList;
import java.util.List;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * 验证行内操作在排序、渲染、刷新和忙碌状态变化后仍准确定位原记录。
 *
 * @author zanghaibin
 */
public class TableRowActionsTest {
    @Test public void targetsSortedRowAndRejectsStaleOrDisabledEditor() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var model = new DefaultTableModel(new Object[][]{{"A", ""}, {"B", ""}}, new String[]{"名称", "操作"});
            JTable table = new JTable(model);
            table.setAutoCreateRowSorter(true);
            boolean[] allowed = {true};
            List<String> calls = new ArrayList<>();
            TableRowActions.install(table, 1, row -> model.getValueAt(row, 0),
                    new TableRowActions.Action("处理", row -> allowed[0], row -> calls.add(model.getValueAt(row, 0).toString())));
            table.getRowSorter().toggleSortOrder(0);
            table.getRowSorter().toggleSortOrder(0);
            assertTrue(table.editCellAt(0, 1));
            JButton editor = (JButton)((JPanel)table.getEditorComponent()).getComponent(0);
            assertEquals("borderless", editor.getClientProperty("JButton.buttonType"));
            // 重绘另一行不能改变正在编辑的目标。
            table.prepareRenderer(table.getCellRenderer(1, 1), 1, 1);
            editor.doClick();
            assertEquals(List.of("B"), calls);
            assertTrue(table.editCellAt(0, 1));
            editor = (JButton)((JPanel)table.getEditorComponent()).getComponent(0);
            allowed[0] = false;
            editor.doClick();
            assertEquals(1, calls.size());
            allowed[0] = true;
            assertTrue(table.editCellAt(0, 1));
            editor = (JButton)((JPanel)table.getEditorComponent()).getComponent(0);
            model.setValueAt("replacement", table.convertRowIndexToModel(0), 0);
            editor.doClick();
            assertEquals("刷新后旧按钮不得作用到替换记录", 1, calls.size());
        });
    }
}
