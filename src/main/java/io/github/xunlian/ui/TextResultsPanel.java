package io.github.xunlian.ui;

import io.github.xunlian.model.*;
import io.github.xunlian.storage.*;
import io.github.xunlian.text.WordDictionary;
import java.awt.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.List;
import javax.swing.*;
import javax.swing.table.*;

/**
 * 展示逐条校对建议、双模式覆盖状态和复核操作，导出证据并将已确认问题沉淀到默认词库。
 *
 * @author zanghaibin
 */
public final class TextResultsPanel extends JPanel {
    private final JTextField search = new JTextField(20);
    private final JComboBox<String> site = new JComboBox<>(new String[]{"全部站点"});
    private final JComboBox<String> source = new JComboBox<>(new String[]{"全部来源", "词库", "模型"});
    private final JCheckBox aggregate = new JCheckBox("合并公共模板", true);
    private final JLabel totals = new JLabel();
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final TableRowSorter<Model> sorter = new TableRowSorter<>(model);
    private final TextReviewStore reviews;
    private java.util.function.BooleanSupplier canReview = () -> false;
    private final java.util.function.Consumer<String> openPage;
    private List<LinkRecord> records = List.of();

    public TextResultsPanel(java.util.function.Consumer<String> openPage) {
        this(openPage, new TextReviewStore(AppDatabase.defaultDatabase()));
    }

    TextResultsPanel(java.util.function.Consumer<String> openPage, TextReviewStore reviews) {
        super(new BorderLayout(0, 8)); this.openPage = openPage;
        this.reviews = reviews;
        JPanel filters = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        filters.add(new JLabel("站点")); filters.add(site);
        site.setPreferredSize(new Dimension(150, 34));
        filters.add(new JLabel("来源")); filters.add(source);
        filters.add(aggregate); filters.add(totals);
        aggregate.addActionListener(e -> refresh(records));
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        search.putClientProperty("JTextField.placeholderText", "搜索站点、页面、命中词或建议");
        button(actions, "导出错敏词CSV", this::export);
        button(actions, "按当前词库复核已有命中", this::reevaluate);
        table.setRowSorter(sorter); table.setAutoResizeMode(JTable.AUTO_RESIZE_ALL_COLUMNS);
        UiTheme.configureResultTable(table, row -> this.openPage.accept(model.rows.get(row).record.url));
        int[] widths = {120, 110, 65, 130, 180, 90, 70, 90, 300};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        ResultDetailsPane detailsPane = new ResultDetailsPane(table, 9,
                row -> model.rows.get(row), row -> details(model.rows.get(row)));
        detailsPane.configureReview(row -> canReview.getAsBoolean(),
                row -> TableRowActions.showMenu(table, row, 9, reviewMenu(row)));
        ResultContextMenu.install(table, this::contextMenu);
        sorter.setRowFilter(new RowFilter<>() {
            @Override public boolean include(Entry<? extends Model, ? extends Integer> entry) {
                Row row = model.rows.get(entry.getIdentifier()); String q = search.getText().trim().toLowerCase(Locale.ROOT);
                return (site.getSelectedIndex() == 0 || Objects.equals(site.getSelectedItem(), row.record.site))
                        && (source.getSelectedIndex() == 0 || source.getSelectedItem().equals(row.finding.source()))
                        && (q.isEmpty() || details(row).toLowerCase(Locale.ROOT).contains(q));
            }
        });
        site.addActionListener(e -> sorter.sort());
        source.addActionListener(e -> sorter.sort());
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { sorter.sort(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { sorter.sort(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { sorter.sort(); }
        });
        JButton coverage = new JButton("查看检测覆盖情况");
        coverage.addActionListener(e -> UiTheme.showResultDetails(this, "错敏词检测覆盖", records.stream()
                .map(r -> r.site + " / " + r.url + "\n" + r.textSummary()).collect(java.util.stream.Collectors.joining("\n\n"))));
        actions.add(coverage);
        add(UiTheme.resultPanel("错敏词", filters, search, actions, null, table), BorderLayout.CENTER);
    }

    JPopupMenu contextMenu(int row) {
        JPopupMenu menu = TableRowActions.menu(table, index -> model.rows.get(index), row,
                new TableRowActions.Action("在浏览器中打开链接", index -> this.openPage.accept(model.rows.get(index).record.url)),
                new TableRowActions.Action("复制链接", index -> ResultContextMenu.copyText(this, model.rows.get(index).record.url)));
        menu.addSeparator();
        JMenu review = new JMenu("人工处理");
        review.setEnabled(canReview.getAsBoolean());
        JPopupMenu choices = reviewMenu(row);
        while (choices.getComponentCount() > 0) review.add(choices.getComponent(0));
        menu.add(review);
        return menu;
    }

    JPopupMenu reviewMenu(int row) {
        JPopupMenu menu = TableRowActions.menu(table, index -> model.rows.get(index), row,
                new TableRowActions.Action("确认问题", index -> canReview.getAsBoolean(), index -> review("确认问题")),
                new TableRowActions.Action("标记误报", index -> canReview.getAsBoolean(), index -> review("误报")),
                new TableRowActions.Action("撤销复核", index -> canReview.getAsBoolean()
                        && !"待复核".equals(model.rows.get(index).decision), index -> review("待复核")),
                new TableRowActions.Action("加入默认词库", index -> canReview.getAsBoolean()
                        && "确认问题".equals(model.rows.get(index).decision), index -> addRule()));
        if (!model.rows.get(row).members.isEmpty()) {
            JMenuItem groupReview = new JMenuItem("标记整组误报（仅当前相同模板证据）");
            groupReview.setEnabled(canReview.getAsBoolean());
            groupReview.addActionListener(e -> reviewGroup(row)); menu.add(groupReview);
        }
        return menu;
    }

    private void reviewGroup(int index) {
        if (!canReview.getAsBoolean()) return;
        Row group = model.rows.get(index);
        try {
            reviews.saveAll(group.members.stream().map(member -> new TextReviewStore.Target(member.record, member.finding)).toList(), "误报");
            refresh(records);
        } catch (java.io.IOException e) { JOptionPane.showMessageDialog(this, "保存复核结论失败，请重试。"); }
    }

    private static void button(JPanel panel, String label, Runnable action) {
        JButton button = new JButton(label); button.addActionListener(e -> action.run()); panel.add(button);
    }

    public void configureReview(java.util.function.BooleanSupplier allowed) { canReview = allowed; }
    private void reevaluate() {
        if (!canReview.getAsBoolean()) { JOptionPane.showMessageDialog(this, "请在检测结束后复核。"); return; }
        List<LinkRecord> snapshot = List.copyOf(records);
        new SwingWorker<TextReevaluationStore.Report, Void>() {
            @Override protected TextReevaluationStore.Report doInBackground() throws Exception {
                return new TextReevaluationStore(AppDatabase.defaultDatabase()).evaluate(snapshot);
            }
            @Override protected void done() {
                try { UiTheme.showResultDetails(TextResultsPanel.this, "历史命中复核（保留原始结果）", get().details()); }
                catch (Exception e) { JOptionPane.showMessageDialog(TextResultsPanel.this, "复核失败，原结果未改动。"); }
            }
        }.execute();
    }
    public void refresh(List<LinkRecord> current) {
        records = List.copyOf(current); List<Row> rows = new ArrayList<>();
        for (String name : records.stream().map(r -> r.site).distinct().sorted().toList()) {
            boolean exists = false;
            for (int i = 0; i < site.getItemCount(); i++) exists |= Objects.equals(name, site.getItemAt(i));
            if (!exists) site.addItem(name);
        }
        for (int i = site.getItemCount() - 1; i > 0; i--) {
            String name = site.getItemAt(i);
            if (records.stream().noneMatch(r -> Objects.equals(name, r.site))) {
                boolean selected = Objects.equals(name, site.getSelectedItem());
                site.removeItemAt(i);
                if (selected) site.setSelectedIndex(0);
            }
        }
        for (LinkRecord r : current) {
            if (r.textScan == null) continue;
            for (TextScan.Finding finding : r.textScan.findings()) {
                String decision;
                try { decision = canReview.getAsBoolean() ? reviews.decision(r, finding) : r.textScan.review(finding); }
                catch (java.io.IOException ex) { decision = "复核记录读取失败"; }
                if (!"复核记录读取失败".equals(decision)) r.textScan.review(finding, decision);
                rows.add(new Row(r, finding, decision));
            }
        }
        totals.setText("出现 " + rows.size() + " 次，涉及 " + rows.stream().map(r -> r.record.url).distinct().count() + " 页");
        if (!rows.equals(model.rows)) {
            Row selected = selected(); model.rows = aggregate.isSelected() ? aggregateRows(rows) : List.copyOf(rows); model.fireTableDataChanged();
            int index = selected == null ? -1 : model.rows.indexOf(selected), view = index < 0 ? -1 : table.convertRowIndexToView(index);
            if (view >= 0) table.setRowSelectionInterval(view, view);
        }
    }
    private static List<Row> aggregateRows(List<Row> rows) {
        Map<List<String>, List<Row>> groups = new LinkedHashMap<>();
        for (Row row : rows) {
            String dom = row.finding.location();
            if (!dom.matches("(?s).*(?:[.# >](?:footer|header|nav)(?:[. >]|$)).*")) {
                groups.put(List.of("occurrence", Integer.toString(groups.size())), List.of(row));
                continue;
            }
            var key = List.of(row.record.site, row.record.textScan.policy, row.finding.category(), row.finding.severity(),
                    row.finding.original(), row.finding.suggestion(), row.finding.reason(),
                    row.finding.source(), row.finding.context().replaceAll("[\\s\\u00a0\\u3000]+", " ").strip(), row.decision);
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(row);
        }
        List<Row> result = new ArrayList<>();
        for (var members : groups.values()) {
            Row first = members.get(0);
            result.add(members.size() == 1 ? first : new Row(first.record, first.finding, first.decision, List.copyOf(members)));
        }
        return List.copyOf(result);
    }

    private Row selected() {
        return table.getSelectedRow() < 0 ? null : model.rows.get(table.convertRowIndexToModel(table.getSelectedRow()));
    }
    private void review(String decision) {
        Row row = selected(); if (row == null) return;
        if (!canReview.getAsBoolean()) { JOptionPane.showMessageDialog(this, "请在检测结束后复核结果。"); return; }
        try { reviews.save(row.record, row.finding, decision); refresh(records); }
        catch (java.io.IOException ex) { JOptionPane.showMessageDialog(this, "保存复核结论失败，请重试。"); }
    }
    private void addRule() {
        Row row = selected(); if (row == null) return;
        if (!canReview.getAsBoolean() || !"确认问题".equals(row.decision)) {
            JOptionPane.showMessageDialog(this, "请先在检测结束后确认该问题，再添加词库规则。"); return;
        }
        JTextField word = new JTextField(row.finding.original()), replacement = new JTextField(row.finding.suggestion());
        JPanel form = new JPanel(new GridLayout(0, 1, 4, 4));
        form.add(new JLabel("请核对词语；语境判断不宜直接作为禁词。仅加入当前主机名的默认词库，下次生效。"));
        form.add(new JLabel("词语")); form.add(word); form.add(new JLabel("建议替换")); form.add(replacement);
        if (JOptionPane.showConfirmDialog(this, form, "加入默认词库", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        try {
            CrawlSettingsStore store = CrawlSettingsStore.defaultStore(); var cfg = store.load();
            String host = java.net.URI.create(row.record.url).getHost();
            if (host == null || word.getText().isBlank()) throw new IllegalArgumentException("站点或词语无效");
            var rules = new ArrayList<>(WordDictionary.parse(cfg.textDetection.rulesCsv));
            var base = new WordDictionary.Rule(word.getText(), replacement.getText(), row.finding.category(), "general", host);
            rules.add(new WordDictionary.Rule(java.util.UUID.randomUUID().toString().replace("-", ""), base.word(), "black",
                    base.category(), base.replacement(), row.finding.reason(), base.severity(), host));
            cfg.textDetection.rulesCsv = WordDictionary.export(rules);
            store.save(cfg); JOptionPane.showMessageDialog(this, "已加入默认词库；下次加载默认配置后生效，独立站点配置请通过 CSV 导入。");
        } catch (Exception ex) { JOptionPane.showMessageDialog(this, "添加词库失败：" + ex.getMessage()); }
    }
    private String details(Row row) {
        if (!row.members.isEmpty()) {
            return "公共模板：出现 " + row.members.size() + " 次；受影响 "
                    + row.members.stream().map(r -> r.record.url).distinct().count() + " 页"
                    + "\n单条复核操作仅作用于代表证据；整组处理请使用整组误报操作。\n\n"
                    + row.members.stream().map(this::details).collect(java.util.stream.Collectors.joining("\n\n"));
        }
        TextScan.Finding f = row.finding;
        return "站点：" + row.record.site + "\n页面：" + row.record.url + "\n类别：" + WordDictionary.displayCode(f.category()) + " / " + WordDictionary.displayCode(f.severity())
                + "\n原文：" + f.original() + "\n建议：" + f.suggestion() + "\n依据：" + f.reason() + "\n上下文：" + f.context()
                + "\n位置：" + f.location() + " / 文本块偏移（UTF-16，模型为脱敏文本）：" + f.offset()
                + (row.record.textScan.locations(f).size() > 1
                        ? "\n合并采集位置：\n" + String.join("\n", row.record.textScan.locations(f)) : "")
                + "\n来源：" + f.source() + "\n人工复核：" + row.decision + "\n覆盖：" + row.record.textSummary();
    }
    private java.util.function.Supplier<List<io.github.xunlian.crawler.Crawler.Summary>> reportSummaries = List::of;

    void configureReportSummaries(java.util.function.Supplier<List<io.github.xunlian.crawler.Crawler.Summary>> summaries) {
        reportSummaries = summaries;
    }

    private void export() {
        java.io.File file = ReportFiles.TEXT.choose(this, reportSummaries.get());
        if (file == null) return;
        StringBuilder csv = new StringBuilder("\ufeff站点,页面,分类,等级,原文,建议,依据,上下文,位置,偏移,来源,复核,覆盖,合并采集位置\r\n");
        for (int i = 0; i < table.getRowCount(); i++) {
            Row group = model.rows.get(table.convertRowIndexToModel(i));
            for (Row row : group.members.isEmpty() ? List.of(group) : group.members) {
            TextScan.Finding f = row.finding;
            csv.append(List.of(row.record.site, row.record.url, WordDictionary.displayCode(f.category()), WordDictionary.displayCode(f.severity()), f.original(), f.suggestion(),
                    f.reason(), f.context(), f.location(), Integer.toString(f.offset()), f.source(), row.decision, row.record.textSummary(),
                    String.join("\n", row.record.textScan.locations(f)))
                    .stream().map(WordDictionary::csvField).collect(java.util.stream.Collectors.joining(","))).append("\r\n");
        }
        }
        try { Files.writeString(file.toPath(), csv, StandardCharsets.UTF_8); }
        catch (java.io.IOException ex) { JOptionPane.showMessageDialog(this, "导出失败：" + ex.getMessage()); }
    }

    /**
     * 关联问题证据、页面与当前人工结论。
     * @author zanghaibin
     */
    private record Row(LinkRecord record, TextScan.Finding finding, String decision, List<Row> members) {
        Row(LinkRecord record, TextScan.Finding finding, String decision) { this(record, finding, decision, List.of()); }
    }
    /**
     * 提供校对结果表格数据。
     * @author zanghaibin
     */
    private static final class Model extends AbstractTableModel {
        private final String[] columns = {"所属站点", "问题分类", "等级", "命中原文", "建议替换", "来源", "偏移", "人工复核", "所在页面", "操作"};
        private List<Row> rows = List.of();
        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return columns.length; }
        @Override public String getColumnName(int column) { return columns[column]; }
        @Override public boolean isCellEditable(int row, int column) { return column == 9; }
        @Override public Object getValueAt(int index, int column) {
            Row row = rows.get(index); TextScan.Finding f = row.finding;
            return switch (column) {
                case 0 -> row.record.site; case 1 -> WordDictionary.displayCode(f.category()); case 2 -> WordDictionary.displayCode(f.severity()); case 3 -> f.original();
                case 4 -> f.suggestion(); case 5 -> f.source(); case 6 -> f.offset(); case 7 -> row.decision;
                case 8 -> row.members.isEmpty() ? row.record.url : "公共模板 · " + row.members.stream().map(r -> r.record.url).distinct().count() + " 页"; default -> "查看详情";
            };
        }
    }
}
