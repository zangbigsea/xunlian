package io.github.xunlian.ui;

import java.awt.*;
import java.util.function.IntFunction;
import javax.swing.*;
import javax.swing.table.TableCellEditor;
import javax.swing.table.TableCellRenderer;

/**
 * 为各类检测结果提供统一的行内详情按钮和可收起的右侧详情区，保持排序后的记录对应关系。
 *
 * @author zanghaibin
 */
public final class ResultDetailsPane extends JSplitPane {
    private final JTable table;
    private final IntFunction<String> provider;
    private final IntFunction<?> identity;
    private Object activeIdentity;
    private int activeRow = -1;
    private final JTextArea text = new JTextArea();
    private final JPanel detail = new JPanel(new BorderLayout(0, 8));
    private final int actionColumn;
    private java.util.function.IntPredicate reviewAllowed;
    private java.util.function.IntConsumer reviewAction;
    private TableRowActions.Action[] extraActions = {};

    public ResultDetailsPane(JTable table, int column, IntFunction<?> identity, IntFunction<String> provider) {
        super(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(table), null);
        this.table = table;
        this.provider = provider;
        this.identity = identity;
        this.actionColumn = column;
        setBorder(BorderFactory.createEmptyBorder());
        setResizeWeight(1);
        setDividerSize(0);
        setContinuousLayout(true);
        text.setEditable(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setMargin(new Insets(10, 12, 10, 12));
        JPanel heading = new JPanel(new BorderLayout());
        heading.add(UiTheme.title("详情与来源", 15), BorderLayout.WEST);
        JButton close = new JButton("收起详情");
        UiTheme.textButton(close);
        close.addActionListener(e -> hideDetails());
        heading.add(close, BorderLayout.EAST);
        detail.add(heading, BorderLayout.NORTH);
        detail.add(new JScrollPane(text), BorderLayout.CENTER);
        detail.setMinimumSize(new Dimension(260, 120));
        detail.setPreferredSize(new Dimension(360, 200));
        installActions();
        table.putClientProperty("result.detailsColumn", column);
        table.putClientProperty("result.detailsPane", this);
        table.getModel().addTableModelListener(e -> refreshDetails());
        table.getSelectionModel().addListSelectionListener(e -> {
            if (e.getValueIsAdjusting() || getRightComponent() == null) return;
            int selected = table.getSelectedRow();
            if (selected >= 0 && selected < table.getRowCount()) {
                int row = table.convertRowIndexToModel(selected);
                activeIdentity = identity.apply(row);
                updateText(row);
            } else {
                // 表格刷新及排序会短暂清空选择；保留仍存在的记录，不能据此收起详情。
                refreshDetails();
            }
        });
    }

    public void showRow(int row) {
        if (row < 0 || row >= table.getModel().getRowCount()) return;
        int view = table.convertRowIndexToView(row);
        if (view < 0) return;
        table.setRowSelectionInterval(view, view);
        activeIdentity = identity.apply(row);
        updateText(row);
        if (getRightComponent() == null) {
            setRightComponent(detail);
            setDividerSize(8);
            setDividerLocation(Math.max(300, getWidth() - 368));
        }
    }

    public void configureReview(java.util.function.IntPredicate allowed, java.util.function.IntConsumer action) {
        reviewAllowed = allowed;
        reviewAction = action;
        installActions();
    }

    void configureActions(TableRowActions.Action... actions) {
        extraActions = actions;
        installActions();
    }

    private void installActions() {
        java.util.List<TableRowActions.Action> actions = new java.util.ArrayList<>();
        actions.add(new TableRowActions.Action("查看详情", this::showRow));
        if (reviewAction != null) actions.add(new TableRowActions.Action("人工处理", reviewAllowed, reviewAction));
        actions.addAll(java.util.List.of(extraActions));
        TableRowActions.install(table, actionColumn, identity, actions.toArray(TableRowActions.Action[]::new));
    }

    private void updateText(int row) {
        activeRow = row;
        String value = provider.apply(row);
        if (!value.equals(text.getText())) { text.setText(value); text.setCaretPosition(0); }
    }

    public void refreshDetails() {
        if (getRightComponent() == null) return;
        if (activeRow >= 0 && activeRow < table.getModel().getRowCount()
                && java.util.Objects.equals(activeIdentity, identity.apply(activeRow))) {
            updateText(activeRow);
            return;
        }
        for (int row = 0; row < table.getModel().getRowCount(); row++) {
            if (java.util.Objects.equals(activeIdentity, identity.apply(row))) {
                updateText(row);
                return;
            }
        }
        hideDetails();
    }

    private void hideDetails() { activeIdentity = null; activeRow = -1; setRightComponent(null); setDividerSize(0); }

}
