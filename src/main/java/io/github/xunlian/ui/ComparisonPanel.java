package io.github.xunlian.ui;

import io.github.xunlian.model.ScanComparison;
import io.github.xunlian.report.ComparisonExporter;
import javax.swing.*;
import javax.swing.table.*;
import javax.swing.event.*;
import java.awt.*;

/**
 * 展示两次历史的异常变化，支持结论与文本筛选、两侧证据查看和后台导出。
 *
 * @author zanghaibin
 */
public final class ComparisonPanel extends JPanel {
    public ComparisonPanel(ScanComparison.Result result) {
        super(new BorderLayout(8, 8)); setBorder(BorderFactory.createEmptyBorder(14, 14, 14, 14));
        JTextArea notes = new JTextArea("基准：" + ComparisonExporter.title(result.baseline()) + "\n本次："
                + ComparisonExporter.title(result.current()) + "\n\n" + String.join("\n", result.notices()));
        notes.setEditable(false); notes.setLineWrap(true); notes.setWrapStyleWord(true); notes.setRows(7);
        JPanel north = new JPanel(new BorderLayout(6, 6)); north.add(new JScrollPane(notes), BorderLayout.NORTH);
        JComboBox<String> outcome = new JComboBox<>(); outcome.addItem("全部结论");
        for (var value : ScanComparison.Outcome.values()) outcome.addItem(value.label + "（" + result.count(value) + "）");
        JTextField search = new JTextField(22); JLabel count = new JLabel();
        JButton html = new JButton("导出对比 HTML"), csv = new JButton("导出对比 CSV");
        JPanel filters = new JPanel(new FlowLayout(FlowLayout.LEFT)); filters.add(outcome); filters.add(search); filters.add(html); filters.add(csv); filters.add(count);
        search.setToolTipText("搜索站点、链接、依据或人工判断"); north.add(filters, BorderLayout.SOUTH); add(north, BorderLayout.NORTH);
        DefaultTableModel model = new DefaultTableModel(new String[]{"对比结论", "站点", "链接", "方式 / 类型", "判断依据", "操作"}, 0) {
            @Override public boolean isCellEditable(int row, int column) { return column == 5; }
        };
        for (var row : result.rows()) model.addRow(new Object[]{row.outcome().label, row.site(), row.url(), row.method() + " / " + row.type(), row.reason(), ""});
        JTable table = new JTable(model); table.setRowHeight(30); table.setAutoCreateRowSorter(true);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        int[] widths = {190, 140, 350, 130, 400};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        @SuppressWarnings("unchecked") TableRowSorter<DefaultTableModel> sorter = (TableRowSorter<DefaultTableModel>) table.getRowSorter();
        java.util.List<String> searchText = result.rows().stream().map(row -> (row.site() + " " + row.url() + " "
                + row.reason() + " " + reviewText(row.before()) + " " + reviewText(row.after())).toLowerCase(java.util.Locale.ROOT)).toList();
        Runnable filter = () -> {
            String query = search.getText().trim().toLowerCase(java.util.Locale.ROOT);
            sorter.setRowFilter(new RowFilter<DefaultTableModel, Integer>() {
                @Override public boolean include(Entry<? extends DefaultTableModel, ? extends Integer> entry) {
                    var row = result.rows().get(entry.getIdentifier());
                    return (outcome.getSelectedIndex() == 0 || row.outcome().ordinal() == outcome.getSelectedIndex() - 1)
                            && (query.isEmpty() || searchText.get(entry.getIdentifier()).contains(query));
                }
            }); count.setText("显示 " + table.getRowCount() + " / " + result.rows().size() + " 条");
        };
        outcome.addActionListener(e -> filter.run()); search.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { filter.run(); }
            public void removeUpdate(DocumentEvent e) { filter.run(); }
            public void changedUpdate(DocumentEvent e) { filter.run(); }
        }); filter.run();
        ResultDetailsPane pane = new ResultDetailsPane(table, 5, row -> result.rows().get(row),
                row -> result.rows().get(row).details());
        pane.configureActions(new TableRowActions.Action("打开链接", row -> UiTheme.openResultPage(this, result.rows().get(row).url())),
                new TableRowActions.Action("复制链接", row -> ResultContextMenu.copyText(this, result.rows().get(row).url())));
        add(pane, BorderLayout.CENTER);
        html.addActionListener(e -> export(result, true, html, csv)); csv.addActionListener(e -> export(result, false, html, csv));
    }
    private static String reviewText(io.github.xunlian.model.LinkRecord record) {
        return record == null ? "" : record.resultReason() + " " + record.manualDetails();
    }
    private void export(ScanComparison.Result result, boolean html, JButton... buttons) {
        JFileChooser chooser = new JFileChooser(); chooser.setSelectedFile(new java.io.File("扫描对比." + (html ? "html" : "csv")));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        java.io.File file = chooser.getSelectedFile();
        if (file.exists() && JOptionPane.showConfirmDialog(this, "文件已存在，是否覆盖？", "导出对比", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        for (JButton b : buttons) b.setEnabled(false);
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws Exception {
                if (html) ComparisonExporter.html(file, result); else ComparisonExporter.csv(file, result); return null;
            }
            @Override protected void done() {
                try { get(); JOptionPane.showMessageDialog(ComparisonPanel.this, "已导出全部对比记录：" + file.getAbsolutePath()); }
                catch (Exception ex) { io.github.xunlian.util.AppLog.error("导出对比失败", ex); JOptionPane.showMessageDialog(ComparisonPanel.this, "导出失败：" + ex.getMessage()); }
                finally { for (JButton b : buttons) b.setEnabled(true); }
            }
        }.execute();
    }
}
