package io.github.xunlian.ui;

import io.github.xunlian.model.ContentScan;
import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.report.ReportExporter;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableRowSorter;

/**
 * 在固定检测概览下按检测类型展示结果，为实时任务和历史快照复用独立的敏感信息视图。
 *
 * @author zanghaibin
 */
public final class DetectionResultsPanel extends JPanel {
    private final CardLayout resultLayout = new CardLayout();
    private final JPanel results = new JPanel(resultLayout);
    private final JPanel[] metricCards = new JPanel[3];
    private final JLabel linkCount = UiTheme.title("0", 23);
    private final JLabel textCount = UiTheme.title("0", 23);
    private final JLabel[] textMetrics = new JLabel[3];
    private final JLabel[] textHintIcons = new JLabel[1];
    private final JPanel textSummary = statistics(new String[] {"已启用", "已检测", "不完整"}, textMetrics,
            textHintIcons,
            "<html>错敏词检测未完整完成的地址数，不是问题条数，可与“已检测”重叠。<br>"
            + "常见原因：文本超限、空词库、模型请求超时或失败、响应无效、任务停止等。<br>"
            + "每个快照默认最多检测 20,000 字符，可在检测设置中调整（1,000～100,000）。<br>"
            + "分块重叠文本也计入额度；具体状态请查看“错敏词 → 检测覆盖”。</html>");
    private final JLabel sensitiveCount = UiTheme.title("0", 23);
    private final JLabel[] linkMetrics = new JLabel[4];
    private final JLabel[] sensitiveMetrics = new JLabel[5];
    private final JLabel[] sensitiveHintIcons = new JLabel[1];
    private final JPanel linkSummary =
            statistics(new String[] {"链接总数", "已检查", "失效", "访问警告"}, linkMetrics, null);
    private final JPanel sensitiveSummary = statistics(new String[] {"涉及地址", "已检测", "未启用", "未检测", "不完整"}, sensitiveMetrics, sensitiveHintIcons,
            "<html>身份证号、手机号检测覆盖不完整的地址数，不是命中条数。<br>"
            + "常见原因：正文截断、达到读取上限或命中证据保存上限。<br>"
            + "可与“已检测”重叠；为 0 不表示所有地址都已检测，还需结合“未检测”判断。</html>");
    private final FindingsModel findingsModel = new FindingsModel();
    private final JTable findingsTable = new JTable(findingsModel);
    private final TableRowSorter<FindingsModel> sorter = new TableRowSorter<>(findingsModel);
    private final JTextField search = new JTextField(18);
    private final JComboBox<String> site = new JComboBox<>(new String[] {"全部站点"});
    private final JComboBox<String> type = new JComboBox<>(new String[] {"全部类型", "身份证号", "手机号"});
    private final java.util.function.Consumer<String> openPage;
    private final java.util.function.Consumer<String> showDetails;
    private java.util.function.BooleanSupplier canReview = () -> false;
    private java.util.function.Consumer<LinkRecord> review = record -> {};
    private java.util.function.Supplier<List<io.github.xunlian.crawler.Crawler.Summary>> reportSummaries = List::of;
    private List<LinkRecord> records = List.of();
    private final TextResultsPanel textResults;

    public DetectionResultsPanel(JComponent links) {
        this(links, null, null);
    }

    DetectionResultsPanel(JComponent links, java.util.function.Consumer<String> openPage,
            java.util.function.Consumer<String> showDetails) {
        super(new BorderLayout(0, 6));
        this.openPage = openPage == null ? url -> UiTheme.openResultPage(this, url) : openPage;
        this.showDetails = showDetails;
        textResults = new TextResultsPanel(this.openPage);
        JPanel overview = new JPanel(new BorderLayout());
        JPanel cards = new JPanel(new GridLayout(1, 3, 12, 0));
        cards.add(metric("链接检测", "异常链接", linkCount, linkSummary, 0, UiTheme.BLUE));
        cards.add(metric("敏感信息", "疑似命中", sensitiveCount, sensitiveSummary, 1, UiTheme.AMBER));
        cards.add(metric("错敏词", "疑似问题", textCount, textSummary, 2, UiTheme.BLUE));
        textSummary.setToolTipText("未命中不代表检测通过，请在错敏词页签查看检测覆盖情况。");
        overview.add(cards, BorderLayout.CENTER);
        add(overview, BorderLayout.NORTH);
        results.add(links, "0");
        results.add(buildSensitivePanel(), "1");
        results.add(textResults, "2");
        add(results, BorderLayout.CENTER);
        selectResult(0);
    }

    private static JPanel statistics(
            String[] names, JLabel[] values, JLabel[] incompleteIcons, String... incompleteHint) {
        JPanel panel = new JPanel(new GridLayout(1, names.length, 8, 0));
        for (int i = 0; i < names.length; i++) {
            JPanel item = new JPanel(new BorderLayout(0, 4));
            values[i] = UiTheme.title("0", 18);
            item.add(values[i], BorderLayout.NORTH);
            JLabel caption = UiTheme.muted(names[i]);
            caption.setFont(caption.getFont().deriveFont(12f));
            if ("不完整".equals(names[i]) && incompleteHint.length > 0) {
                String hint = incompleteHint[0];
                JPanel captionRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
                JLabel warn = new JLabel("\u26A0");
                warn.setFont(new Font("Segoe UI Symbol", Font.PLAIN, 13));
                warn.setForeground(UiTheme.AMBER);
                warn.getAccessibleContext().setAccessibleName("检测不完整说明");
                if (incompleteIcons != null && incompleteIcons.length > 0) incompleteIcons[0] = warn;
                // 整个统计格可点击：点击弹出完整说明；悬停提示保持不变。
                java.awt.event.MouseAdapter click = new java.awt.event.MouseAdapter() {
                    @Override public void mouseClicked(java.awt.event.MouseEvent event) {
                        UiTheme.showResultDetails(item, "检测不完整说明", plainHint(hint));
                    }
                };
                for (JComponent target : new JComponent[] {item, values[i], caption, captionRow, warn}) {
                    target.addMouseListener(click);
                    target.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                    target.setToolTipText(hint);
                }
                captionRow.add(caption);
                captionRow.add(warn);
                item.add(captionRow, BorderLayout.SOUTH);
            } else {
                item.add(caption, BorderLayout.SOUTH);
            }
            panel.add(item);
        }
        return panel;
    }

    /** 将悬停说明中的 HTML 文本转换为弹窗展示的纯文本。 */
    private static String plainHint(String hint) {
        return hint.replace("<html>", "").replace("</html>", "")
                .replace("<br>", "\n").trim();
    }

    /** 警示图标随统计值变色：存在不完整地址时琥珀色，为 0 时灰色弱化。 */
    private static void setIncompleteIcon(JLabel icon, boolean active) {
        if (icon != null) icon.setForeground(active ? UiTheme.AMBER : UiTheme.MUTED);
    }

    private JPanel metric(String title, String unit, JLabel value, JPanel summary, int index, Color color) {
        JPanel panel = UiTheme.card(new BorderLayout(0, 6));
        JPanel heading = new JPanel(new BorderLayout());
        JPanel label = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        JLabel accent = new JLabel("●");
        accent.setForeground(color);
        accent.setFont(accent.getFont().deriveFont(10f));
        label.add(accent);
        label.add(UiTheme.title(title, 14));
        value.setFont(value.getFont().deriveFont(Font.BOLD, 22f));
        value.setForeground(color);
        label.add(value);
        label.add(UiTheme.muted(unit));
        heading.add(label, BorderLayout.WEST);
        JButton open = new JButton("明细 →");
        open.setToolTipText("查看" + title + "明细");
        UiTheme.textButton(open);
        open.setForeground(UiTheme.MUTED);
        open.addActionListener(e -> selectResult(index));
        heading.add(open, BorderLayout.EAST);
        panel.add(heading, BorderLayout.NORTH);

        summary.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(0xEDF0F5)),
                BorderFactory.createEmptyBorder(6, 8, 0, 0)));
        panel.add(summary, BorderLayout.SOUTH);
        UiTheme.transparentPanels(panel);
        metricCards[index] = panel;
        bindMetricClick(panel, new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent event) {
                if (SwingUtilities.isLeftMouseButton(event)) selectResult(index);
            }
        });
        return panel;
    }

    private void selectResult(int index) {
        resultLayout.show(results, Integer.toString(index));
        for (int i = 0; i < metricCards.length; i++) {
            metricCards[i].setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(i == index ? UiTheme.BLUE : new Color(0xE4E7EC)),
                    BorderFactory.createEmptyBorder(8, 12, 8, 12)));
        }
    }

    private static void bindMetricClick(Component component, java.awt.event.MouseAdapter click) {
        // 保留明细按钮和“不完整”说明各自的点击行为。
        if (component instanceof JButton || (component.isCursorSet()
                && component.getCursor().getType() == Cursor.HAND_CURSOR)) return;
        component.addMouseListener(click);
        component.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        if (component instanceof JPanel panel) {
            for (Component child : panel.getComponents()) bindMetricClick(child, click);
        }
    }

    private JPanel buildSensitivePanel() {
        JPanel filters = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        search.putClientProperty("JTextField.placeholderText", "搜索页面、类型或脱敏证据");
        filters.add(new JLabel("站点"));
        filters.add(site);
        filters.add(new JLabel("类型"));
        filters.add(type);
        site.setPreferredSize(new Dimension(150, 34));
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        JButton export = new JButton("导出敏感信息CSV");
        export.addActionListener(e -> exportSensitive());
        actions.add(export);
        findingsTable.setRowSorter(sorter);
        UiTheme.configureResultTable(findingsTable, row -> this.openPage.accept(findingsModel.rows.get(row).record.url));
        int[] widths = {130, 90, 360, 420};
        for (int i = 0; i < widths.length; i++)
            findingsTable.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        new ResultDetailsPane(findingsTable, 4, row -> findingsModel.rows.get(row),
                row -> findingDetails(findingsModel.rows.get(row)));
        new ResultContextMenu(findingsTable, row -> findingsModel.rows.get(row).record,
                () -> canReview.getAsBoolean(), record -> review.accept(record), openPage,
                text -> ResultContextMenu.copyText(this, text));
        sorter.setRowFilter(new RowFilter<>() {
            @Override public boolean include(Entry<? extends FindingsModel, ? extends Integer> entry) {
                FindingRow row = findingsModel.rows.get(entry.getIdentifier());
                String q = search.getText().trim().toLowerCase(Locale.ROOT);
                return (site.getSelectedIndex() == 0 || Objects.equals(site.getSelectedItem(), row.record.site))
                        && (type.getSelectedIndex() == 0 || type.getSelectedItem().equals(row.finding.type()))
                        && (q.isEmpty() || (row.record.site + " " + row.record.url + " " + row.finding.type()
                                + " " + row.finding.evidence()).toLowerCase(Locale.ROOT).contains(q));
            }
        });
        search.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { sorter.sort(); }
            public void removeUpdate(DocumentEvent e) { sorter.sort(); }
            public void changedUpdate(DocumentEvent e) { sorter.sort(); }
        });
        site.addActionListener(e -> sorter.sort());
        type.addActionListener(e -> sorter.sort());
        return UiTheme.resultPanel("敏感信息", filters, search, actions, null, findingsTable);
    }

    /** 保持页签和筛选不变，只在命中变化时重建表格，避免定时刷新打断选中项。 */
    public void refresh(List<LinkRecord> current) {
        records = List.copyOf(current);
        textResults.refresh(records);
        int textFindings = 0, textEnabled = 0, textChecked = 0, textPartial = 0;
        for (LinkRecord record : records) {
            if (Boolean.TRUE.equals(record.textDetectionEnabled)) textEnabled++;
            if (record.textScan == null) continue;
            textFindings += record.textScan.findings().size();
            if (record.textScan.checked) textChecked++;
            if (record.textScan.partial) textPartial++;
        }
        textCount.setText(String.format("%,d", textFindings));
        int[] textValues = {textEnabled, textChecked, textPartial};
        for (int i = 0; i < textValues.length; i++) textMetrics[i].setText(String.format("%,d", textValues[i]));
        textMetrics[2].setForeground(textPartial > 0 ? UiTheme.AMBER : UiTheme.TEXT);
        setIncompleteIcon(textHintIcons[0], textPartial > 0);
        List<FindingRow> rows = new ArrayList<>();
        int abnormal = 0, broken = 0, warnings = 0, checked = 0, affected = 0, contentChecked = 0, partial = 0, disabled = 0;
        for (LinkRecord record : records) {
            LinkRecord.Level level = record.linkLevel();
            if (level == LinkRecord.Level.BROKEN || level == LinkRecord.Level.WARN) abnormal++;
            if (level == LinkRecord.Level.BROKEN) broken++;
            if (level == LinkRecord.Level.WARN) warnings++;
            if (level != LinkRecord.Level.PENDING && level != LinkRecord.Level.SKIPPED) checked++;
            if (Boolean.FALSE.equals(record.contentDetectionEnabled)) disabled++;
            if (record.contentScan == null) continue;
            if (record.contentScan.checked) contentChecked++;
            if (record.contentScan.partial) partial++;
            List<ContentScan.Finding> findings = record.contentScan.findings();
            if (!findings.isEmpty()) affected++;
            for (ContentScan.Finding finding : findings) rows.add(new FindingRow(record, finding));
        }
        linkCount.setText(String.format("%,d", abnormal));
        int[] linkValues = {records.size(), checked, broken, warnings};
        for (int i = 0; i < linkValues.length; i++) linkMetrics[i].setText(String.format("%,d", linkValues[i]));
        linkMetrics[2].setForeground(broken > 0 ? UiTheme.RED : UiTheme.TEXT);
        linkMetrics[3].setForeground(warnings > 0 ? UiTheme.AMBER : UiTheme.TEXT);
        sensitiveCount.setText(String.format("%,d", rows.size()));
        int[] sensitiveValues = {affected, contentChecked, disabled, Math.max(0, records.size() - contentChecked - disabled), partial};
        for (int i = 0; i < sensitiveValues.length; i++) sensitiveMetrics[i].setText(String.format("%,d", sensitiveValues[i]));
        sensitiveMetrics[4].setForeground(partial > 0 ? UiTheme.AMBER : UiTheme.TEXT);
        setIncompleteIcon(sensitiveHintIcons[0], partial > 0);
        sensitiveSummary.setToolTipText("已检测正文 " + contentChecked + "；检测不完整 " + partial
                + "；未启用 " + disabled + "；其余未检测/未取得正文（含待检查、已排除和旧版历史）。");
        if (!rows.equals(findingsModel.rows)) {
            FindingRow selected = selectedFinding();
            findingsModel.rows = rows;
            findingsModel.fireTableDataChanged();
            int index = rows.indexOf(selected);
            int view = index < 0 ? -1 : findingsTable.convertRowIndexToView(index);
            if (view >= 0) findingsTable.setRowSelectionInterval(view, view);
            ((ResultDetailsPane) findingsTable.getClientProperty("result.detailsPane")).refreshDetails();
        }
        for (String name : records.stream().map(r -> r.site).distinct().sorted().toList()) {
            boolean exists = false;
            for (int i = 0; i < site.getItemCount(); i++) exists |= Objects.equals(name, site.getItemAt(i));
            if (!exists) site.addItem(name);
        }
        // 新任务开始时删除旧站点选项，避免旧筛选导致新结果全部不可见。
        for (int i = site.getItemCount() - 1; i > 0; i--) {
            String name = site.getItemAt(i);
            if (records.stream().noneMatch(r -> Objects.equals(name, r.site))) {
                boolean selected = Objects.equals(name, site.getSelectedItem());
                site.removeItemAt(i);
                if (selected) site.setSelectedIndex(0);
            }
        }
    }

    public void configureReview(java.util.function.BooleanSupplier allowed, java.util.function.Consumer<LinkRecord> action) {
        canReview = allowed;
        textResults.configureReview(allowed);
        review = action;
        if (findingsTable.getClientProperty("result.detailsPane") instanceof ResultDetailsPane pane)
            pane.configureReview(row -> canReview.getAsBoolean(), row -> review.accept(findingsModel.rows.get(row).record));
    }

    public void configureReportSummaries(java.util.function.Supplier<List<io.github.xunlian.crawler.Crawler.Summary>> summaries) {
        reportSummaries = Objects.requireNonNull(summaries);
        textResults.configureReportSummaries(summaries);
    }

    private FindingRow selectedFinding() {
        int row = findingsTable.getSelectedRow();
        return row < 0 ? null : findingsModel.rows.get(findingsTable.convertRowIndexToModel(row));
    }

    private String findingDetails(FindingRow row) {
        LinkRecord record = row.record;
        String details = "信息类型：" + row.finding.type() + "\n脱敏证据：" + row.finding.evidence()
                + "\n所在页面/资源：" + record.url + "\n链接访问：" + record.linkLevel().label
                + "；" + record.accessSummary() + "\n敏感信息检测：" + record.contentSummary();
        if (showDetails != null) showDetails.accept(details);
        return details;
    }

    private void exportSensitive() {
        java.io.File file = ReportFiles.SENSITIVE.choose(this, reportSummaries.get());
        if (file == null) return;
        // 导出当前筛选对应的逐条命中，而非重新读取正在变化的扫描对象。
        List<ReportExporter.SensitiveRow> selected = new ArrayList<>();
        for (int i = 0; i < findingsTable.getRowCount(); i++) {
            FindingRow row = findingsModel.rows.get(findingsTable.convertRowIndexToModel(i));
            selected.add(new ReportExporter.SensitiveRow(row.record.site, row.record.url,
                    row.finding.type(), row.finding.evidence(), row.record.contentSummary()));
        }
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws Exception {
                ReportExporter.exportSensitiveCsv(file, selected);
                return null;
            }
            @Override protected void done() {
                try { get(); JOptionPane.showMessageDialog(DetectionResultsPanel.this, "已导出 " + selected.size() + " 条命中。"); }
                catch (Exception ex) { JOptionPane.showMessageDialog(DetectionResultsPanel.this, "导出失败：" + ex.getMessage()); }
            }
        }.execute();
    }

    /**
     * 将脱敏命中与所属链接关联，保留按页面定位和独立展示的依据。
     *
     * @author zanghaibin
     */
    private record FindingRow(LinkRecord record, ContentScan.Finding finding) {}

    /**
     * 逐条展示脱敏命中，避免将号码种类、访问状态和检测原因挤入同一行。
     *
     * @author zanghaibin
     */
    private static final class FindingsModel extends AbstractTableModel {
        private final String[] columns = {"所属站点", "信息类型", "脱敏证据及来源", "所在页面/资源", "操作"};
        private List<FindingRow> rows = List.of();
        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return columns.length; }
        @Override public String getColumnName(int column) { return columns[column]; }
        @Override public boolean isCellEditable(int row, int column) { return column == 4; }
        @Override public Object getValueAt(int row, int column) {
            FindingRow item = rows.get(row);
            return switch (column) {
                case 0 -> item.record.site;
                case 1 -> item.finding.type();
                case 2 -> item.finding.evidence();
                case 3 -> item.record.url;
                default -> "查看详情";
            };
        }
    }
}
