package io.github.xunlian.ui;

import io.github.xunlian.crawler.Crawler;
import java.awt.*;
import java.util.List;
import java.util.Objects;
import javax.swing.*;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;

/**
 * 按站点及执行阶段格式化展示耗时快照，并单独展示排序后的慢页面，区分累计工作耗时和站点用时。
 *
 * @author zanghaibin
 */
public final class TimingAnalysisPanel extends JPanel {
    public TimingAnalysisPanel(List<Crawler.Summary> summaries) {
        super(new BorderLayout(0, 12));
        JPanel header = new JPanel(new BorderLayout(0, 8));
        JPanel filters = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        JComboBox<String> site = new JComboBox<>(new String[] {"全部站点"});
        summaries.stream().map(s -> Objects.toString(s.site, s.startUrl)).distinct().sorted().forEach(site::addItem);
        filters.add(new JLabel("站点")); filters.add(site);
        filters.add(UiTheme.muted("打开时的快照 · " + summaries.size() + " 个站点"));
        header.add(filters, BorderLayout.NORTH);
        header.add(UiTheme.muted("各阶段为累计工作耗时，并发及浏览器子阶段存在重叠，不能相加作为总用时。"), BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);
        DefaultTableModel phases = model("所属站点", "执行阶段", "累计耗时 (ms)", "运行中", "排队中", "补充说明");
        DefaultTableModel slow = model("所属站点", "页面地址", "累计耗时 (ms)", "操作");
        for (Crawler.Summary s : summaries) {
            String name = Objects.toString(s.site, s.startUrl);
            phases.addRow(new Object[] {name, "站点执行用时", s.durationMs, null, null, "含任务等待，不与工作耗时相加"});
            phases.addRow(new Object[] {name, "HTTP 请求", s.timingAvailable ? s.httpMs : null, s.httpActive, s.httpQueued, "HTTP 处理累计耗时"});
            phases.addRow(new Object[] {name, "重试等待", s.timingAvailable ? s.retryWaitMs : null, null, s.retryQueued, "已重试 " + s.retries + " 次；仅累计已结束的等待"});
            phases.addRow(new Object[] {name, "浏览器总计", s.timingAvailable ? s.browserMs : null, s.browserActive, s.browserQueued, "包含导航、稳定等待和内容交互"});
            phases.addRow(new Object[] {name, "渲染导航", s.timingAvailable ? s.navigationMs : null, null, null, "浏览器子阶段"});
            phases.addRow(new Object[] {name, "首次稳定等待", s.timingAvailable ? s.initialWaitMs : null, null, null, "浏览器子阶段"});
            phases.addRow(new Object[] {name, "内容采集及交互", s.timingAvailable ? s.interactionMs : null, null, null, "内容采集、翻页和栏目切换"});
            if (s.slowPages != null) s.slowPages.entrySet().stream()
                    .sorted(java.util.Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(java.util.Map.Entry.comparingByKey()))
                    .limit(20).forEach(entry -> slow.addRow(new Object[] {name, entry.getKey(), entry.getValue(), ""}));
        }
        JTable phaseTable = table(phases, new int[] {140, 150, 130, 75, 75, 340});
        JTable slowTable = table(slow, new int[] {140, 650, 130});
        TableRowActions.install(slowTable, 3, row -> slow.getValueAt(row, 0) + "\n" + slow.getValueAt(row, 1),
                new TableRowActions.Action("打开页面", row -> UiTheme.openResultPage(this, slow.getValueAt(row, 1).toString())),
                new TableRowActions.Action("复制链接", row -> ResultContextMenu.copyText(this, slow.getValueAt(row, 1).toString())));
        slowTable.getRowSorter().setSortKeys(List.of(new RowSorter.SortKey(2, SortOrder.DESCENDING)));
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("阶段耗时", new JScrollPane(phaseTable));
        JPanel slowPanel = new JPanel(new BorderLayout(0, 8));
        slowPanel.add(UiTheme.muted("每站前 20 个慢页面 · 含 HTTP 处理及浏览器执行，不含排队；点击耗时表头可排序。"), BorderLayout.NORTH);
        slowPanel.add(new JScrollPane(slowTable), BorderLayout.CENTER);
        tabs.addTab("慢页面 · " + slow.getRowCount(), slowPanel);
        add(tabs, BorderLayout.CENTER);
        JLabel empty = UiTheme.muted(summaries.isEmpty() ? "尚无检测数据，开始检测后可查看耗时。" : "— 表示未记录或不适用；运行数及排队数为打开窗口时的状态。");
        add(empty, BorderLayout.SOUTH);
        site.addActionListener(e -> {
            for (JTable table : new JTable[] {phaseTable, slowTable}) {
                @SuppressWarnings("unchecked")
                TableRowSorter<DefaultTableModel> sorter = (TableRowSorter<DefaultTableModel>) table.getRowSorter();
                sorter.setRowFilter(new RowFilter<>() {
                    @Override public boolean include(Entry<? extends DefaultTableModel, ? extends Integer> row) {
                        return site.getSelectedIndex() == 0 || Objects.equals(site.getSelectedItem(), row.getValue(0));
                    }
                });
            }
        });
    }

    private static DefaultTableModel model(String... columns) {
        return new DefaultTableModel(columns, 0) {
            @Override public boolean isCellEditable(int row, int column) { return "操作".equals(getColumnName(column)); }
            @Override public Class<?> getColumnClass(int column) {
                if ("操作".equals(getColumnName(column))) return String.class;
                if (column == 2) return Long.class;
                if (column == 3 || column == 4) return Integer.class;
                return String.class;
            }
        };
    }

    private static JTable table(DefaultTableModel model, int[] widths) {
        JTable table = new JTable(model);
        table.setRowHeight(34);
        table.setAutoCreateRowSorter(true);
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        table.setDefaultRenderer(Long.class, new DefaultTableCellRenderer() {
            @Override protected void setValue(Object value) {
                setHorizontalAlignment(SwingConstants.RIGHT);
                setText(value instanceof Number number ? String.format("%,d", number.longValue()) : "—");
            }
        });
        return table;
    }
}
