package io.github.xunlian.ui;

import io.github.xunlian.model.LinkRecord;
import java.awt.Point;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import javax.swing.*;

/**
 * 为链接及敏感信息列表复用同一右键菜单，按点击位置选择记录并共享打开、复制和人工处理操作。
 *
 * @author zanghaibin
 */
public final class ResultContextMenu {
    private final JTable table;
    private final IntFunction<LinkRecord> records;
    private final BooleanSupplier canReview;
    private final Consumer<LinkRecord> review;
    private final Consumer<String> open;
    private final Consumer<String> copy;

    public ResultContextMenu(JTable table, IntFunction<LinkRecord> records, BooleanSupplier canReview,
            Consumer<LinkRecord> review) {
        this(table, records, canReview, review, url -> UiTheme.openResultPage(table, url), text -> copyText(table, text));
    }

    ResultContextMenu(JTable table, IntFunction<LinkRecord> records, BooleanSupplier canReview,
            Consumer<LinkRecord> review, Consumer<String> open, Consumer<String> copy) {
        this.table = table; this.records = records; this.canReview = canReview;
        this.review = review; this.open = open; this.copy = copy;
        table.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) { popup(event); }
            @Override public void mouseReleased(MouseEvent event) { popup(event); }
        });
        table.setToolTipText("双击结果行打开所在页面；右键查看更多操作；点击“查看详情”查看证据");
    }

    static void install(JTable table, IntFunction<JPopupMenu> menuForRow) {
        table.setToolTipText("双击结果行打开所在页面；右键打开、复制链接；行内查看详情或人工处理");
        table.addMouseListener(new MouseAdapter() {
            private void show(MouseEvent event) {
                if (!event.isPopupTrigger()) return;
                int row = table.rowAtPoint(event.getPoint());
                if (row < 0) return;
                if (table.isEditing()) table.getCellEditor().cancelCellEditing();
                table.setRowSelectionInterval(row, row);
                menuForRow.apply(table.convertRowIndexToModel(row)).show(table, event.getX(), event.getY());
            }
            @Override public void mousePressed(MouseEvent event) { show(event); }
            @Override public void mouseReleased(MouseEvent event) { show(event); }
        });
    }

    private void popup(MouseEvent event) {
        if (!event.isPopupTrigger()) return;
        JPopupMenu menu = menuAt(event.getPoint());
        if (menu != null) menu.show(table, event.getX(), event.getY());
    }

    JPopupMenu menuAt(Point point) {
        int row = table.rowAtPoint(point);
        if (row < 0) return null;
        if (table.isEditing()) table.getCellEditor().cancelCellEditing();
        table.setRowSelectionInterval(row, row);
        LinkRecord record = records.apply(table.convertRowIndexToModel(row));
        JPopupMenu menu = new JPopupMenu();
        JMenuItem manual = item("人工处理（确认 / 误报 / 忽略 / 撤销）…", () -> {
            if (canReview.getAsBoolean()) review.accept(record);
        });
        manual.setEnabled(canReview.getAsBoolean());
        menu.add(manual); menu.addSeparator();
        menu.add(item("在浏览器中打开链接", () -> open.accept(record.url)));
        record.sources.stream().sorted().findFirst().ifPresent(source ->
                menu.add(item("打开来源页面", () -> open.accept(source))));
        menu.addSeparator();
        menu.add(item("复制链接", () -> copy.accept(record.url)));
        JMenuItem sources = item("复制所有来源页面", () -> copy.accept(String.join("\n", record.sources.stream().sorted().toList())));
        sources.setEnabled(!record.sources.isEmpty());
        menu.add(sources);
        return menu;
    }

    private static JMenuItem item(String title, Runnable action) {
        JMenuItem item = new JMenuItem(title);
        item.addActionListener(event -> action.run());
        return item;
    }

    static void copyText(java.awt.Component parent, String text) {
        try { Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null); }
        catch (Exception ex) { JOptionPane.showMessageDialog(parent, "复制失败：" + ex.getMessage()); }
    }
}
