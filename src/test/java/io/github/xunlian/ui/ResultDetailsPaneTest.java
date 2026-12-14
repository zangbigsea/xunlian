package io.github.xunlian.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableRowSorter;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * 验证扫描期间的整表刷新、增量更新及排序不会因临时清空选中行而收起详情或显示错误记录。
 *
 * @author zanghaibin
 */
public class ResultDetailsPaneTest {
    @Test public void inlineReviewTargetsSortedRowAndRechecksBusyState() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            javax.swing.table.DefaultTableModel model = new javax.swing.table.DefaultTableModel(
                    new Object[][] {{"A", "查看详情"}, {"B", "查看详情"}}, new String[] {"链接", "操作"});
            JTable table = new JTable(model); table.setAutoCreateRowSorter(true);
            table.getRowSorter().toggleSortOrder(0); table.getRowSorter().toggleSortOrder(0);
            ResultDetailsPane pane = new ResultDetailsPane(table, 1, row -> model.getValueAt(row, 0), row -> "详情");
            boolean[] allowed = {true};
            List<Object> reviewed = new ArrayList<>();
            pane.configureReview(row -> allowed[0], row -> reviewed.add(model.getValueAt(row, 0)));
            assertTrue(table.editCellAt(0, 1));
            JPanel actions = (JPanel) table.getEditorComponent();
            JButton review = (JButton) actions.getComponent(1);
            assertEquals("人工处理", review.getText());
            assertEquals("borderless", review.getClientProperty("JButton.buttonType"));
            review.doClick();
            assertEquals(List.of("B"), reviewed);
            assertTrue(table.editCellAt(0, 1));
            review = (JButton) ((JPanel) table.getEditorComponent()).getComponent(1);
            allowed[0] = false; review.doClick();
            assertEquals("扫描开始后不能执行人工处理", 1, reviewed.size());
            assertTrue(table.editCellAt(0, 1));
            assertFalse(((JButton) ((JPanel) table.getEditorComponent()).getComponent(1)).isEnabled());
            table.getCellEditor().cancelCellEditing();
        });
    }

    @Test public void keepsRecordAndUpdatesEvidenceWhileSelectionIsReset() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            List<String[]> rows = new ArrayList<>();
            rows.add(new String[] {"A", "A 原证据"});
            rows.add(new String[] {"B", "B 证据"});
            AbstractTableModel model = new AbstractTableModel() {
                @Override public int getRowCount() { return rows.size(); }
                @Override public int getColumnCount() { return 3; }
                @Override public Object getValueAt(int row, int column) { return column == 2 ? "查看详情" : rows.get(row)[column]; }
            };
            JTable table = new JTable(model);
            table.setRowSorter(new TableRowSorter<>(model));
            ResultDetailsPane pane = new ResultDetailsPane(table, 2, row -> rows.get(row)[0], row -> rows.get(row)[1]);
            pane.showRow(0);
            assertNotNull(pane.getRightComponent());
            Collections.swap(rows, 0, 1);
            rows.get(1)[1] = "A 扫描中的新证据";
            model.fireTableDataChanged();
            assertEquals(-1, table.getSelectedRow());
            assertNotNull("整表刷新不能自动收起详情", pane.getRightComponent());
            JTextArea text = (JTextArea) ((JScrollPane) ((JPanel) pane.getRightComponent()).getComponent(1)).getViewport().getView();
            assertEquals("A 扫描中的新证据", text.getText());
            rows.add(new String[] {"C", "C 证据"});
            model.fireTableRowsInserted(2, 2);
            model.fireTableRowsUpdated(0, 2);
            table.getRowSorter().toggleSortOrder(0);
            pane.refreshDetails();
            assertNotNull(pane.getRightComponent());
            assertEquals("A 扫描中的新证据", text.getText());
            table.setRowSelectionInterval(table.convertRowIndexToView(0), table.convertRowIndexToView(0));
            assertEquals("B 证据", text.getText());
            rows.clear(); model.fireTableDataChanged();
            assertNull("记录已移除时清理旧详情", pane.getRightComponent());
        });
    }
}
