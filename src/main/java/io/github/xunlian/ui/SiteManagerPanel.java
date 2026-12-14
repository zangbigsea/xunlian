package io.github.xunlian.ui;

import io.github.xunlian.storage.SiteEntry;
import io.github.xunlian.util.UrlUtil;

import java.awt.*;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableRowSorter;

/**
 * 维护网站及负责人，通过弹窗编辑资料和独立检测设置，支持行内操作、批量导入导出及发送检测。
 *
 * @author zanghaibin
 */
public class SiteManagerPanel extends JPanel {

    private final SiteTableModel model = new SiteTableModel();
    private final JTable table =
            new JTable(model) {
                @Override
                public boolean editCellAt(int row, int column, java.util.EventObject e) {
                    boolean res = super.editCellAt(row, column, e);
                    if (res) {
                        SwingUtilities.invokeLater(
                                () -> {
                                    Component comp = getEditorComponent();
                                    if (comp != null) {
                                        comp.requestFocusInWindow();
                                        if (comp instanceof JTextField tf) {
                                            tf.selectAll();
                                        }
                                    }
                                });
                    }
                    return res;
                }
            };
    private final TableRowSorter<SiteTableModel> sorter = new TableRowSorter<>(model);
    private final JTextField filterField = new JTextField(18);
    private final JLabel infoLabel = new JLabel();
    private boolean repositoryLoaded;

    private final Consumer<List<String>> onSendToCheck;

    public SiteManagerPanel(Consumer<List<String>> onSendToCheck) {
        super(new BorderLayout(8, 8));
        this.onSendToCheck = onSendToCheck;
        setBorder(BorderFactory.createEmptyBorder(16, 20, 16, 20));

        add(UiTheme.section("网址库", "维护常用网站与负责人，一次录入，随时选择检测。", buildToolbar()), BorderLayout.NORTH);
        add(buildTablePanel(), BorderLayout.CENTER);
        add(buildBottomBar(), BorderLayout.SOUTH);
        loadFromDisk();
        updateInfo();
    }

    private JComponent buildToolbar() {
        JPanel wrap = new JPanel(new BorderLayout(8, 6));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        JButton btnAdd = new JButton("添加网站");
        JButton btnDel = new JButton("删除选中");
        JButton btnSelectAll = new JButton("全选");
        JButton btnImport = new JButton("导入CSV/TXT");
        JButton btnExport = new JButton("导出CSV");
        JButton btnSave = new JButton("立即保存");

        btnAdd.addActionListener(e -> editWebsite(-1));
        btnDel.addActionListener(e -> deleteSelected());
        btnSelectAll.addActionListener(e -> table.selectAll());
        btnImport.addActionListener(e -> importCsv());
        btnExport.addActionListener(e -> exportCsv());
        btnSave.addActionListener(e -> saveToDisk(true));

        left.add(btnAdd);
        left.add(btnDel);
        left.add(btnSelectAll);
        left.add(new JSeparator(SwingConstants.VERTICAL));
        left.add(btnImport);
        left.add(btnExport);
        left.add(btnSave);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        right.add(new JLabel("搜索:"));
        right.add(filterField);
        filterField.putClientProperty("JTextField.placeholderText", "搜索名称、网址或负责人");

        filterField
                .getDocument()
                .addDocumentListener(
                        new DocumentListener() {
                            public void insertUpdate(DocumentEvent e) {
                                applyFilter();
                            }

                            public void removeUpdate(DocumentEvent e) {
                                applyFilter();
                            }

                            public void changedUpdate(DocumentEvent e) {
                                applyFilter();
                            }
                        });

        JPanel topBar = new JPanel(new BorderLayout(8, 0));
        topBar.add(left, BorderLayout.WEST);
        topBar.add(right, BorderLayout.EAST);

        wrap.add(topBar, BorderLayout.NORTH);
        return wrap;
    }

    private JComponent buildTablePanel() {
        sorter.setSortsOnUpdates(false);
        table.setRowSorter(sorter);
        table.setRowHeight(34);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        table.setSurrendersFocusOnKeystroke(true);

        UiTheme.configureResultTable(table, this::editWebsite);
        table.putClientProperty("result.detailsColumn", 3);
        table.setToolTipText("双击网站行编辑资料；行内维护检测设置、填入检测或删除。");
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        int[] widths = {420, 200, 260, 330};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        var actions = table.getColumnModel().getColumn(3);
        actions.setMinWidth(330);
        actions.setCellRenderer(new SiteActionCell());
        actions.setCellEditor(new SiteActionCell());
        sorter.setSortable(3, false);

        JScrollPane sp = new JScrollPane(table);
        sp.setBorder(BorderFactory.createEmptyBorder());
        return UiTheme.section("网站列表", "通过行内按钮编辑网站资料和检测设置；支持多选批量操作。", sp);
    }

    private JComponent buildBottomBar() {
        JPanel p = UiTheme.card(new BorderLayout(8, 0));
        updateInfo();
        p.add(infoLabel, BorderLayout.WEST);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        JButton btnUseSelected = new JButton("将选中网址填入检测");
        JButton btnUseAll = new JButton("全量填入检测");
        UiTheme.primary(btnUseSelected);
        btnUseAll.setFont(btnUseAll.getFont().deriveFont(Font.BOLD));

        btnUseSelected.addActionListener(e -> sendSelected());
        btnUseAll.addActionListener(e -> sendAll());

        actions.add(btnUseSelected);
        actions.add(btnUseAll);
        p.add(actions, BorderLayout.EAST);
        UiTheme.transparentPanels(p);
        return p;
    }

    // ------------------------------------------------------------ 操作

    private void editSiteSettings() {
        stopEditing();
        if (table.getSelectedRowCount() != 1) {
            JOptionPane.showMessageDialog(this, "请选择一个网站编辑独立设置。"); return;
        }
        String url = model.get(table.convertRowIndexToModel(table.getSelectedRow())).url;
        if (!isValidUrlEntry(url)) { JOptionPane.showMessageDialog(this, "请先填写有效网站地址。"); return; }
        var store = io.github.xunlian.storage.SiteCrawlSettingsStore.defaultStore();
        var panel = new CrawlSettingsPanel(false);
        try {
            var saved = store.load(url);
            panel.loadFrom(saved == null ? io.github.xunlian.storage.CrawlSettingsStore.defaultStore().load() : saved);
            Object[] options = {"保存独立设置", "改用任务设置", "取消"};
            int result = JOptionPane.showOptionDialog(this, panel, "站点设置：" + url,
                    JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
            if (result == 0) {
                var config = new io.github.xunlian.config.CrawlConfig(); panel.applyTo(config); store.save(url, config);
                JOptionPane.showMessageDialog(this, "已保存独立设置，新任务执行此入口时生效。");
            } else if (result == 1) { store.clear(url); JOptionPane.showMessageDialog(this, "已改用任务设置。"); }
        } catch (java.io.IOException | IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "站点设置失败", JOptionPane.ERROR_MESSAGE);
        } finally {
            // 对话框关闭后释放词库编辑草稿，未保存的修改不会遗留到数据库。
            panel.discardWordDraft();
        }
    }

    private void applyFilter() {
        String q = filterField.getText().trim().toLowerCase();
        sorter.setRowFilter(
                q.isEmpty()
                        ? null
                        : new RowFilter<SiteTableModel, Integer>() {
                            @Override
                            public boolean include(
                                    Entry<? extends SiteTableModel, ? extends Integer> entry) {
                                SiteEntry se = model.get(entry.getIdentifier());
                                return se.name.toLowerCase().contains(q)
                                        || se.url.toLowerCase().contains(q)
                                        || se.ownerEmail.toLowerCase().contains(q);
                            }
                        });
    }

    private void editWebsite(int row) {
        SiteEntry original = row < 0 ? null : model.get(row);
        JTextField url = new JTextField(original == null ? "https://" : original.url, 38);
        JTextField name = new JTextField(original == null ? "" : original.name, 38);
        JTextField email = new JTextField(original == null ? "" : original.ownerEmail, 38);
        JPanel form = UiTheme.settingsForm("网站地址", url, "网站名称", name, "负责人邮箱", email);
        form.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        while (JOptionPane.showConfirmDialog(this, form, original == null ? "添加网站" : "编辑网站",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            String address = url.getText().trim();
            if (!isValidUrlEntry(address) || !address.matches("(?i)^https?://[^/\\s]+.*$")) {
                JOptionPane.showMessageDialog(this, "请输入有效的 HTTP 或 HTTPS 网站地址。"); continue;
            }
            boolean duplicate = model.entries().stream().anyMatch(e -> e != original && e.url.equalsIgnoreCase(address));
            if (duplicate) { JOptionPane.showMessageDialog(this, "该网站地址已存在。"); continue; }
            SiteEntry entry = new SiteEntry(address, email.getText().trim(), name.getText().trim());
            if (original == null) model.add(entry);
            else { model.rows.set(row, entry); model.fireTableRowsUpdated(row, row); }
            saveToDisk(false);
            break;
        }
    }

    /**
     * 复用检测结果的文字按钮样式，并按排序后的行定位网站操作。
     *
     * @author zanghaibin
     */
    private class SiteActionCell extends AbstractCellEditor
            implements javax.swing.table.TableCellRenderer, javax.swing.table.TableCellEditor {
        private final JPanel panel = UiTheme.rowActionsPanel();
        private int modelRow;

        SiteActionCell() {
            String[] labels = {"编辑网站", "检测设置", "填入检测", "删除"};
            for (int i = 0; i < labels.length; i++) {
                final int action = i;
                JButton button = new JButton(labels[i]);
                UiTheme.textButton(button);
                button.addActionListener(e -> {
                    int target = modelRow;
                    fireEditingStopped();
                    if (target < 0 || target >= model.getRowCount()) return;
                    int viewRow = table.convertRowIndexToView(target);
                    if (viewRow < 0) return;
                    table.setRowSelectionInterval(viewRow, viewRow);
                    switch (action) {
                        case 0 -> editWebsite(target);
                        case 1 -> editSiteSettings();
                        case 2 -> sendSelected();
                        case 3 -> deleteSelected();
                    }
                });
                panel.add(button);
            }
        }

        private Component prepare(JTable source, boolean selected, int row) {
            modelRow = source.convertRowIndexToModel(row);
            panel.setBackground(selected ? source.getSelectionBackground() : source.getBackground());
            return panel;
        }
        @Override public Object getCellEditorValue() { return ""; }
        @Override public Component getTableCellRendererComponent(JTable source, Object value, boolean selected,
                boolean focus, int row, int column) { return prepare(source, selected, row); }
        @Override public Component getTableCellEditorComponent(JTable source, Object value, boolean selected,
                int row, int column) { return prepare(source, selected, row); }
    }

    private void deleteSelected() {
        int[] viewRows = table.getSelectedRows();
        if (viewRows.length == 0) {
            JOptionPane.showMessageDialog(this, "请先在表格中选择要删除的行");
            return;
        }
        if (JOptionPane.showConfirmDialog(
                        this,
                        "确定删除选中的 " + viewRows.length + " 条记录吗？",
                        "删除确认",
                        JOptionPane.YES_NO_OPTION)
                != JOptionPane.YES_OPTION) {
            return;
        }
        int[] modelRows = new int[viewRows.length];
        for (int i = 0; i < viewRows.length; i++) {
            modelRows[i] = table.convertRowIndexToModel(viewRows[i]);
        }
        model.removeRows(modelRows);
        saveToDisk(false);
    }

    private void importCsv() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("选择待导入的 CSV / TXT（每行：网站地址,网站名称,负责人邮箱；兼容旧两列格式）");
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        try {
            List<SiteEntry> loaded = SiteEntry.load(fc.getSelectedFile());
            int added = model.mergeAll(loaded);
            saveToDisk(false);
            JOptionPane.showMessageDialog(this, "成功导入 " + added + " 条新记录（已跳过重复网址）。");
        } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("SiteManagerPanel 操作异常", ex);
            JOptionPane.showMessageDialog(this, "导入失败：" + ex.getMessage());
        }
    }

    private void exportCsv() {
        stopEditing();
        JFileChooser fc = new JFileChooser();
        fc.setSelectedFile(new File("待检测网址列表.csv"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File f = fc.getSelectedFile();
        if (!f.getName().toLowerCase().endsWith(".csv")) {
            f = new File(f.getParentFile(), f.getName() + ".csv");
        }
        try {
            SiteEntry.save(f, model.entries());
            JOptionPane.showMessageDialog(this, "已导出至：\n" + f.getAbsolutePath());
        } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("SiteManagerPanel 操作异常", ex);
            JOptionPane.showMessageDialog(this, "导出失败：" + ex.getMessage());
        }
    }

    private void sendSelected() {
        stopEditing();
        int[] viewRows = table.getSelectedRows();
        if (viewRows.length == 0) {
            JOptionPane.showMessageDialog(this, "请先在表格中选择要检测的网址（可用 Ctrl/Shift 多选，或点“全选”）");
            return;
        }
        List<String> urls = new ArrayList<>();
        for (int vr : viewRows) {
            SiteEntry e = model.get(table.convertRowIndexToModel(vr));
            if (isValidUrlEntry(e.url)) {
                urls.add(e.url.trim());
            }
        }
        if (urls.isEmpty()) {
            JOptionPane.showMessageDialog(this, "选中行中没有有效的网站地址");
            return;
        }
        onSendToCheck.accept(urls);
    }

    private void sendAll() {
        stopEditing();
        List<String> urls = new ArrayList<>();
        for (SiteEntry e : model.entries()) {
            if (isValidUrlEntry(e.url)) {
                urls.add(e.url.trim());
            }
        }
        if (urls.isEmpty()) {
            JOptionPane.showMessageDialog(this, "网址库中暂无有效网址，请先新增或导入。");
            return;
        }
        onSendToCheck.accept(urls);
    }

    private static boolean isValidUrlEntry(String u) {
        if (u == null) {
            return false;
        }
        u = u.trim();
        return !u.isEmpty() && !u.equalsIgnoreCase("https://") && !u.equalsIgnoreCase("http://");
    }

    private void stopEditing() {
        if (table.isEditing() && table.getCellEditor() != null) {
            table.getCellEditor().stopCellEditing();
        }
    }

    private void loadFromDisk() {
        try {
            model.setAll(SiteEntry.loadDefault());
            repositoryLoaded = true;
        } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("SiteManagerPanel 操作异常", ex);
            JOptionPane.showMessageDialog(this, "网址库加载失败：" + ex.getMessage());
        }
    }

    private void saveToDisk(boolean showMsg) {
        stopEditing();
        boolean saved = writeToDisk();
        if (showMsg && saved) {
            JOptionPane.showMessageDialog(
                    this,
                    "已保存 " + model.getRowCount() + " 条网址到：\n" + "本地数据库 data/xunlian.mv.db");
        }
    }

    private boolean writeToDisk() {
        if (!repositoryLoaded) {
            JOptionPane.showMessageDialog(this, "网址库尚未成功加载，请检查数据库并重启程序后再保存，以免覆盖原有数据。");
            return false;
        }
        try {
            SiteEntry.saveDefault(model.entries());
            updateInfo();
            return true;
        } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("SiteManagerPanel 操作异常", ex);
            JOptionPane.showMessageDialog(this, "保存失败：" + ex.getMessage());
            return false;
        }
    }

    private void updateInfo() {
        infoLabel.setText("共维护 " + model.getRowCount() + " 个网址  |  自动保存到本地数据库");
    }

    // ------------------------------------------------------------ 对外提供数据与多选弹窗

    /** 返回网址库中有效条目的副本。 */
    public List<SiteEntry> getValidEntries() {
        stopEditing();
        List<SiteEntry> out = new ArrayList<>();
        for (SiteEntry e : model.entries()) {
            if (isValidUrlEntry(e.url)) {
                out.add(new SiteEntry(e.url, e.ownerEmail, e.name));
            }
        }
        return out;
    }

    /** 根据 URL/域名匹配负责人邮箱 */
    public String findOwnerEmail(String targetUrl) {
        String targetEntry = UrlUtil.normalizeInput(targetUrl);
        if (targetEntry == null) return "";
        targetEntry = targetEntry.replaceFirst("(?i)^https?://", "");
        String targetHost = UrlUtil.hostOf(targetUrl);
        String hostEmail = "";
        for (SiteEntry e : model.entries()) {
            if (e.url == null || e.ownerEmail == null || e.ownerEmail.trim().isEmpty()) {
                continue;
            }
            String entry = UrlUtil.normalizeInput(e.url);
            if (entry == null) continue;
            entry = entry.replaceFirst("(?i)^https?://", "");
            if (targetEntry.equals(entry)) return e.ownerEmail.trim();
            if (hostEmail.isEmpty() && !targetHost.isEmpty()
                    && targetHost.equals(UrlUtil.hostOf(entry))
                    && "/".equals(java.net.URI.create("https://" + entry).getRawPath())) {
                hostEmail = e.ownerEmail.trim();
            }
        }
        return hostEmail;
    }

    /** 弹出带复选框的网址选择对话框，支持多选、全选、搜索，返回选中的网址列表；取消返回 null */
    public List<String> showSelectDialog(Component parent) {
        List<SiteEntry> all = getValidEntries();
        if (all.isEmpty()) {
            JOptionPane.showMessageDialog(parent, "网址维护库中暂无网址，请先在“网址库”页签中新增或导入。");
            return null;
        }
        return SiteSelectDialog.pick(parent, all);
    }

    // ------------------------------------------------------------ 内部表格模型

    /**
     * 将网址库条目映射为可编辑的表格数据。
     *
     * @author zanghaibin
     */
    private class SiteTableModel extends AbstractTableModel {
        private final String[] cols = {"网站地址", "网站名称", "负责人邮箱", "操作"};
        private final List<SiteEntry> rows = new ArrayList<>();

        void setAll(List<SiteEntry> list) {
            rows.clear();
            rows.addAll(list);
            fireTableDataChanged();
        }

        int mergeAll(List<SiteEntry> list) {
            Map<String, SiteEntry> existing = new LinkedHashMap<>();
            for (SiteEntry e : rows) {
                existing.put(e.url.toLowerCase(), e);
            }
            int added = 0;
            for (SiteEntry e : list) {
                if (e.url.isEmpty()) {
                    continue;
                }
                if (!existing.containsKey(e.url.toLowerCase())) {
                    rows.add(e);
                    existing.put(e.url.toLowerCase(), e);
                    added++;
                }
            }
            if (added > 0) {
                fireTableDataChanged();
            }
            return added;
        }

        int add(SiteEntry e) {
            rows.add(e);
            int idx = rows.size() - 1;
            fireTableDataChanged();
            return idx;
        }

        void removeRows(int[] indices) {
            java.util.Arrays.sort(indices);
            for (int i = indices.length - 1; i >= 0; i--) {
                rows.remove(indices[i]);
            }
            fireTableDataChanged();
        }

        SiteEntry get(int row) {
            return rows.get(row);
        }

        List<SiteEntry> entries() {
            return new ArrayList<>(rows);
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return cols.length;
        }

        @Override
        public String getColumnName(int col) {
            return cols[col];
        }

        @Override
        public Class<?> getColumnClass(int col) {
            return String.class;
        }

        @Override
        public boolean isCellEditable(int row, int col) {
            return col == 3;
        }

        @Override
        public Object getValueAt(int row, int col) {
            SiteEntry e = rows.get(row);
            return col == 0 ? e.url : col == 1 ? e.name : col == 2 ? e.ownerEmail : "";
        }

        @Override
        public void setValueAt(Object val, int row, int col) {
            if (col == 3) return;
            SiteEntry e = rows.get(row);
            String s = val == null ? "" : val.toString().trim();
            if (col == 0) {
                e.url = s;
            } else if (col == 1) {
                e.name = s;
            } else {
                e.ownerEmail = s;
            }
            fireTableCellUpdated(row, col);
            writeToDisk();
        }
    }

    // ------------------------------------------------------------ 从网址库多选/全选弹窗

    /**
     * 展示网址库选择对话框，支持筛选和选择待检测站点。
     *
     * @author zanghaibin
     */
    private static class SiteSelectDialog extends JDialog {
        private final SelectModel selectModel;
        private final TableRowSorter<SelectModel> sorter;
        private boolean confirmed = false;
        private final JLabel selectionInfo = new JLabel();
        private final JButton btnOk = new JButton("加入检测列表");

        private SiteSelectDialog(Window owner, List<SiteEntry> entries) {
            super(owner, "从网址库选择", ModalityType.APPLICATION_MODAL);
            selectModel = new SelectModel(entries);
            sorter = new TableRowSorter<>(selectModel);

            JTable t = new JTable(selectModel);
            t.setRowSorter(sorter);
            t.setRowHeight(34);
            t.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
            selectModel.addTableModelListener(e -> updateSelectionInfo());
            updateSelectionInfo();
            t.getColumnModel().getColumn(0).setMaxWidth(55);
            t.getColumnModel().getColumn(1).setPreferredWidth(400);
            t.getColumnModel().getColumn(2).setPreferredWidth(200);
            t.getColumnModel().getColumn(3).setPreferredWidth(230);

            JTextField qField = new JTextField(22);
            qField.getDocument()
                    .addDocumentListener(
                            new DocumentListener() {
                                private void update() {
                                    String q = qField.getText().trim().toLowerCase();
                                    sorter.setRowFilter(
                                            q.isEmpty()
                                                    ? null
                                                    : new RowFilter<SelectModel, Integer>() {
                                                        @Override
                                                        public boolean include(
                                                                Entry<
                                                                                ? extends
                                                                                        SelectModel,
                                                                                ? extends Integer>
                                                                        entry) {
                                                            SiteEntry e =
                                                                    selectModel.entries.get(
                                                                            entry.getIdentifier());
                                                            return e.name.toLowerCase().contains(q)
                                                                    || e.url.toLowerCase().contains(q)
                                                                    || e.ownerEmail
                                                                            .toLowerCase()
                                                                            .contains(q);
                                                        }
                                                    });
                                }

                                public void insertUpdate(DocumentEvent e) {
                                    update();
                                }

                                public void removeUpdate(DocumentEvent e) {
                                    update();
                                }

                                public void changedUpdate(DocumentEvent e) {
                                    update();
                                }
                            });

            JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
            JButton btnAll = new JButton("全选网址库");
            JButton btnFiltered = new JButton("选中搜索结果");
            JButton btnNone = new JButton("全不选");
            JButton btnInvert = new JButton("反选");
            btnAll.addActionListener(
                    e -> {
                        if (t.isEditing()) t.getCellEditor().stopCellEditing();
                        java.util.Arrays.fill(selectModel.checked, true);
                        selectModel.fireTableDataChanged();
                    });
            btnFiltered.addActionListener(
                    e -> {
                        setVisibleChecks(t, true);
                    });
            btnNone.addActionListener(
                    e -> {
                        if (t.isEditing()) t.getCellEditor().stopCellEditing();
                        java.util.Arrays.fill(selectModel.checked, false);
                        selectModel.fireTableDataChanged();
                    });
            btnInvert.setText("反选搜索结果");
            btnInvert.addActionListener(
                    e -> {
                        if (t.isEditing()) t.getCellEditor().stopCellEditing();
                        for (int vr = 0; vr < t.getRowCount(); vr++) {
                            int mr = t.convertRowIndexToModel(vr);
                            selectModel.checked[mr] = !selectModel.checked[mr];
                        }
                        selectModel.fireTableDataChanged();
                    });
            top.add(btnAll);
            top.add(btnFiltered);
            top.add(btnNone);
            top.add(btnInvert);
            top.add(new JLabel("   搜索:"));
            top.add(qField);

            JPanel bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 6));

            JButton btnCancel = new JButton("取消");
            UiTheme.primary(btnOk);
            btnOk.addActionListener(
                    e -> {
                        if (t.isEditing()) t.getCellEditor().stopCellEditing();
                        if (!btnOk.isEnabled()) return;
                        confirmed = true;
                        dispose();
                    });
            btnCancel.addActionListener(e -> dispose());
            bottom.add(selectionInfo);
            bottom.add(btnCancel);
            bottom.add(btnOk);

            JPanel root = new JPanel(new BorderLayout(6, 6));
            root.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
            root.add(top, BorderLayout.NORTH);
            root.add(new JScrollPane(t), BorderLayout.CENTER);
            root.add(bottom, BorderLayout.SOUTH);
            setContentPane(root);
            getRootPane().setDefaultButton(btnOk);
            getRootPane()
                    .registerKeyboardAction(
                            e -> dispose(),
                            KeyStroke.getKeyStroke("ESCAPE"),
                            JComponent.WHEN_IN_FOCUSED_WINDOW);
            setMinimumSize(new Dimension(1050, 400));
            setSize(1080, 520);
            setLocationRelativeTo(owner);
        }

        private void updateSelectionInfo() {
            int count = 0;
            for (boolean checked : selectModel.checked) if (checked) count++;
            selectionInfo.setText(
                    "已选 " + count + " / " + selectModel.checked.length + " 个网站（含搜索隐藏项）");
            btnOk.setEnabled(count > 0);
        }

        private void setVisibleChecks(JTable t, boolean val) {
            if (t.isEditing()) t.getCellEditor().stopCellEditing();
            for (int vr = 0; vr < t.getRowCount(); vr++) {
                int mr = t.convertRowIndexToModel(vr);
                selectModel.checked[mr] = val;
            }
            selectModel.fireTableDataChanged();
        }

        static List<String> pick(Component parent, List<SiteEntry> entries) {
            Window w = SwingUtilities.getWindowAncestor(parent);
            SiteSelectDialog dlg = new SiteSelectDialog(w, entries);
            dlg.setVisible(true);
            if (!dlg.confirmed) {
                return null;
            }
            List<String> out = new ArrayList<>();
            for (int i = 0; i < entries.size(); i++) {
                if (dlg.selectModel.checked[i]) {
                    out.add(entries.get(i).url.trim());
                }
            }
            return out;
        }

        /**
         * 保存网址选择对话框中的条目及其选择状态。
         *
         * @author zanghaibin
         */
        private static class SelectModel extends AbstractTableModel {
            private final String[] cols = {"选择", "网站地址", "网站名称", "负责人邮箱"};
            private final List<SiteEntry> entries;
            private final boolean[] checked;

            SelectModel(List<SiteEntry> entries) {
                this.entries = entries;
                this.checked = new boolean[entries.size()];
                // 初始不勾选，由用户明确选择要检测的网站。
            }

            @Override
            public int getRowCount() {
                return entries.size();
            }

            @Override
            public int getColumnCount() {
                return cols.length;
            }

            @Override
            public String getColumnName(int col) {
                return cols[col];
            }

            @Override
            public Class<?> getColumnClass(int col) {
                return col == 0 ? Boolean.class : String.class;
            }

            @Override
            public boolean isCellEditable(int row, int col) {
                return col == 0;
            }

            @Override
            public Object getValueAt(int row, int col) {
                if (col == 0) return checked[row];
                SiteEntry e = entries.get(row);
                return col == 1 ? e.url : col == 2 ? e.name : e.ownerEmail;
            }

            @Override
            public void setValueAt(Object val, int row, int col) {
                if (col == 0) {
                    boolean selected = Boolean.TRUE.equals(val);
                    checked[row] = selected;
                    fireTableDataChanged();
                }
            }
        }
    }
}
