package io.github.xunlian.ui;

import io.github.xunlian.model.*;
import io.github.xunlian.storage.ManualReviewStore;
import javax.swing.*;
import java.awt.*;

/**
 * 提供人工确认、误报、忽略及撤销入口，明确作用范围和到期时间并异步保存。
 *
 * @author zanghaibin
 */
public final class ManualReviewDialog {
    private ManualReviewDialog() {}

    public static void manage(Component parent, Runnable changed) {
        ManualReviewStore store = ManualReviewStore.defaultStore();
        java.util.List<ManualReview> rules = store.list();
        javax.swing.table.DefaultTableModel model = new javax.swing.table.DefaultTableModel(
                new String[]{"站点", "链接", "请求方式", "原判断", "范围", "有效期", "状态", "备注", "操作"}, 0) {
            @Override public boolean isCellEditable(int row, int column) { return column == 8; }
        };
        for (ManualReview r : rules) model.addRow(new Object[]{r.site, r.url, r.method, r.decision,
                r.runId.isEmpty() ? "后续扫描" : "本次扫描 " + r.runId,
                r.expiresAt == 0 ? "长期" : java.time.Instant.ofEpochMilli(r.expiresAt)
                        .atZone(java.time.ZoneId.of("Asia/Shanghai")).toLocalDate().toString(),
                r.revoked ? "已撤销" : r.expiresAt > 0 && r.expiresAt <= System.currentTimeMillis()
                        ? "已过期" : "待与扫描证据匹配", r.note, ""});
        JTable table = new JTable(model); table.setAutoCreateRowSorter(true); table.setRowHeight(28);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JScrollPane scroll = new JScrollPane(table); scroll.setPreferredSize(new Dimension(1050, 350));
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.add(new JLabel("规则仍需匹配扫描证据；撤销不修改原始扫描结果。"), BorderLayout.NORTH);
        panel.add(scroll, BorderLayout.CENTER);
        java.util.Set<ManualReview> pending = new java.util.HashSet<>();
        TableRowActions.install(table, 8, rules::get,
                new TableRowActions.Action("撤销规则", row -> !rules.get(row).revoked && !pending.contains(rules.get(row)), row -> {
                    ManualReview selected = rules.get(row);
                    String note = JOptionPane.showInputDialog(panel, "撤销备注（选填，最多 2000 字）：");
                    if (note == null) return;
                    if (note.length() > 2000) { JOptionPane.showMessageDialog(panel, "备注最多 2000 字，未撤销。"); return; }
                    pending.add(selected); table.repaint();
                    new SwingWorker<Void, Void>() {
                        @Override protected Void doInBackground() throws Exception { store.revoke(selected, note); return null; }
                        @Override protected void done() {
                            pending.remove(selected);
                            try { get(); selected.revoked = true; model.setValueAt("已撤销", row, 6); changed.run(); }
                            catch (Exception ex) { JOptionPane.showMessageDialog(panel, "撤销失败：" + ex.getMessage()); }
                            table.repaint();
                        }
                    }.execute();
                }));
        JOptionPane.showOptionDialog(parent, panel, "人工规则管理", JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, new String[]{"关闭"}, "关闭");
    }
    public static void show(Component parent, LinkRecord record, String runId, Runnable changed) {
        if (runId == null || record.level == LinkRecord.Level.PENDING || record.level == LinkRecord.Level.SKIPPED) {
            JOptionPane.showMessageDialog(parent, "请选择已完成检测、具有历史任务编号的链接。"); return;
        }
        ManualReviewStore store = ManualReviewStore.defaultStore();
        store.apply(record, runId);
        JComboBox<String> action = new JComboBox<>(new String[]{"已确认问题", "已标记误报", "已忽略", "撤销人工判断"});
        JComboBox<String> scope = new JComboBox<>(new String[]{"仅本次扫描", "同站点、同链接及请求方式的后续扫描"});
        JComboBox<String> expiry = new JComboBox<>(new String[]{"7 天", "30 天", "90 天", "长期（证据变化即失效）"});
        JTextArea note = new JTextArea(4, 36); note.setLineWrap(true); note.setWrapStyleWord(true);
        if (record.manualReview != null) {
            action.setSelectedItem(record.manualReview.decision);
            scope.setSelectedIndex(record.manualReview.runId.isEmpty() ? 1 : 0);
            note.setText(record.manualReview.note);
        }
        JPanel panel = buildForm(record, action, scope, expiry, note);
        while (JOptionPane.showOptionDialog(parent, panel, "人工处理", JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, new String[] {"保存处理", "取消"}, "保存处理") == 0) {
            if (note.getText().length() > 2000) {
                JOptionPane.showMessageDialog(parent, "备注最多 2000 字，可留空。"); continue;
            }
            boolean revoke = action.getSelectedIndex() == 3;
            String selectedScope = scope.getSelectedIndex() == 0 ? runId : "";
            String decision = revoke ? (record.manualReview == null ? "已忽略" : record.manualReview.decision) : (String) action.getSelectedItem();
            long deadline = expiry.getSelectedIndex() == 3 ? 0 : System.currentTimeMillis()
                    + new long[]{7, 30, 90}[expiry.getSelectedIndex()] * 86400000L;
            String comment = note.getText();
            new SwingWorker<Void, Void>() {
                @Override protected Void doInBackground() throws Exception {
                    store.save(record, selectedScope, decision, comment, deadline, revoke); return null;
                }
                @Override protected void done() {
                    try { get(); store.apply(record, runId); changed.run(); }
                    catch (Exception ex) {
                        io.github.xunlian.util.AppLog.error("人工处理保存失败", ex);
                        JOptionPane.showMessageDialog(parent, "保存失败：" + ex.getMessage());
                    }
                }
            }.execute();
            return;
        }
    }

    static JPanel buildForm(LinkRecord record, JComboBox<String> action, JComboBox<String> scope,
            JComboBox<String> expiry, JTextArea note) {
        JPanel panel = new JPanel(new BorderLayout(0, 18));
        panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 4, 8));
        JPanel context = new JPanel(new BorderLayout(0, 8));
        JTextField url = new JTextField(record.url);
        url.setEditable(false); url.setCaretPosition(0);
        url.setToolTipText(record.url);
        context.add(url, BorderLayout.CENTER);
        JLabel current = new JLabel("当前状态：" + record.manualSummary());
        current.setForeground(UiTheme.BLUE);
        context.add(current, BorderLayout.SOUTH);
        panel.add(UiTheme.section("处理对象", "人工判断不改变原始异常统计，也不会跳过后续扫描。", context), BorderLayout.NORTH);
        JPanel fields = new JPanel(new GridBagLayout());
        addField(fields, 0, "处理结论", action, "选择确认问题、标记误报、忽略或撤销原判断。");
        addField(fields, 1, "作用范围", scope, "仅匹配本条完整地址及请求身份，不扩展到整站。");
        addField(fields, 2, "有效期", expiry, "证据变化或到期后需要重新确认；撤销时不使用此项。");
        note.setRows(4); note.setColumns(36);
        note.setLineWrap(true); note.setWrapStyleWord(true);
        note.setMargin(new Insets(8, 10, 8, 10));
        addField(fields, 3, "处理备注", new JScrollPane(note), "选填，可补充核实依据或处理原因，最多 2000 字。");
        JPanel formBody = new JPanel(new BorderLayout());
        formBody.add(fields, BorderLayout.NORTH);
        UiTheme.alignControls(fields);
        panel.add(formBody, BorderLayout.CENTER);
        panel.setPreferredSize(new Dimension(620, 510));
        action.addActionListener(e -> expiry.setEnabled(action.getSelectedIndex() != 3));
        return panel;
    }

    private static void addField(JPanel form, int row, String title, JComponent field, String hint) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0; c.gridy = row * 2; c.anchor = GridBagConstraints.NORTHWEST;
        c.insets = new Insets(7, 0, 0, 16);
        JLabel label = new JLabel(title); label.setLabelFor(field);
        form.add(label, c);
        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(2, 0, 0, 0);
        form.add(field, c);
        c.gridy++; c.insets = new Insets(5, 0, 12, 0);
        form.add(UiTheme.muted(hint), c);
    }
}
