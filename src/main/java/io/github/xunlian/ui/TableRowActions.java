package io.github.xunlian.ui;

import java.awt.*;
import java.util.Objects;
import java.util.function.*;
import javax.swing.*;
import javax.swing.table.*;

/**
 * 为数据列表提供统一的行内文字按钮，在排序、过滤和刷新后校验操作目标。
 *
 * @author zanghaibin
 */
final class TableRowActions extends AbstractCellEditor implements TableCellRenderer, TableCellEditor {
    /**
     * 定义一项行操作及其可用条件。
     * @author zanghaibin
     */
    record Action(String label, IntPredicate enabled, IntConsumer execute) {
        Action(String label, IntConsumer execute) { this(label, row -> true, execute); }
    }

    private final JTable table;
    private final IntFunction<?> identity;
    private final Action[] actions;
    private final JPanel panel = UiTheme.rowActionsPanel();
    private int modelRow = -1;
    private Object key;

    private TableRowActions(JTable table, IntFunction<?> identity, Action[] actions) {
        this.table = table; this.identity = identity; this.actions = actions;
        for (Action action : actions) {
            JButton button = new JButton(action.label());
            UiTheme.textButton(button);
            button.addActionListener(event -> {
                int target = modelRow;
                Object expected = key;
                fireEditingStopped();
                if (target < 0 || target >= table.getModel().getRowCount()
                        || !Objects.equals(expected, identity.apply(target)) || !action.enabled().test(target)) return;
                int view = table.convertRowIndexToView(target);
                if (view < 0) return;
                table.setRowSelectionInterval(view, view);
                action.execute().accept(target);
            });
            panel.add(button);
        }
    }

    static void install(JTable table, int modelColumn, IntFunction<?> identity, Action... actions) {
        TableColumn column = table.getColumnModel().getColumn(table.convertColumnIndexToView(modelColumn));
        TableRowActions renderer = new TableRowActions(table, identity, actions);
        column.setCellRenderer(renderer);
        column.setCellEditor(new TableRowActions(table, identity, actions));
        int width = renderer.panel.getPreferredSize().width + 12;
        column.setMinWidth(width); column.setPreferredWidth(width);
        table.setRowHeight(Math.max(table.getRowHeight(), 34));
    }

    static JPopupMenu menu(JTable table, IntFunction<?> identity, int row, Action... actions) {
        Object expected = identity.apply(row);
        JPopupMenu menu = new JPopupMenu();
        for (Action action : actions) {
            JMenuItem item = new JMenuItem(action.label());
            item.setEnabled(action.enabled().test(row));
            item.addActionListener(event -> {
                if (row >= table.getModel().getRowCount() || !Objects.equals(expected, identity.apply(row))
                        || !action.enabled().test(row)) return;
                int view = table.convertRowIndexToView(row);
                if (view < 0) return;
                table.setRowSelectionInterval(view, view);
                action.execute().accept(row);
            });
            menu.add(item);
        }
        return menu;
    }

    static void showMenu(JTable table, int row, int column, JPopupMenu menu) {
        Rectangle cell = table.getCellRect(table.convertRowIndexToView(row), table.convertColumnIndexToView(column), true);
        menu.show(table, cell.x, cell.y + cell.height);
    }

    private Component prepare(JTable source, boolean selected, int row) {
        modelRow = source.convertRowIndexToModel(row);
        key = identity.apply(modelRow);
        for (int i = 0; i < actions.length; i++) panel.getComponent(i).setEnabled(actions[i].enabled().test(modelRow));
        panel.setBackground(selected ? source.getSelectionBackground() : source.getBackground());
        return panel;
    }

    @Override public Object getCellEditorValue() { return ""; }
    @Override public Component getTableCellRendererComponent(JTable source, Object value, boolean selected,
            boolean focused, int row, int column) { return prepare(source, selected, row); }
    @Override public Component getTableCellEditorComponent(JTable source, Object value, boolean selected,
            int row, int column) { return prepare(source, selected, row); }
}
