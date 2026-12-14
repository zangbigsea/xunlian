package io.github.xunlian.ui;

import io.github.xunlian.config.TextDetectionConfig;
import io.github.xunlian.storage.AppDatabase;
import io.github.xunlian.storage.DetectWordStore;
import io.github.xunlian.text.WordDictionary;
import java.awt.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import javax.swing.*;

/**
 * 编辑可组合的词库和模型校对参数、结构化词库与白名单，支持词库 CSV 导入导出和 API Key 直接配置。
 *
 * <p>词库查询使用数据库物理分页：过滤、排序与 LIMIT/OFFSET 均在内置数据库完成，界面每次只
 * 加载当前页。编辑在独立的词库草稿范围上进行，点击保存（保存为默认 / 保存独立设置）时才
 * 写回正式范围，取消编辑不会影响已保存词库。
 *
 * @author zanghaibin
 */
public final class TextDetectionSettingsPanel extends JPanel {
    /** 词库表格的模型列名，前八列与 wcm_detect_word 字段对应，末列为行内操作。 */
    private static final String[] WORD_COLUMNS =
            {"ID", "关键字", "红黑类型", "错误类型", "修改建议", "建议说明", "错误级别", "站点（兼容）", "操作"};

    /** 词库表格模型列到数据库排序列的映射，未列出的列不支持点击排序。 */
    private static final java.util.Map<Integer, String> SORTABLE_MODEL_COLUMNS = java.util.Map.of(
            1, "word", 2, "detect_type", 3, "error_type", 4, "suggestion", 5, "suggestion_desc", 6, "error_level");

    private final JCheckBox dictionary = new JCheckBox("词库检测"), model = new JCheckBox("模型检测");
    private final JTabbedPane tabs = new JTabbedPane();
    private final DetectWordStore wordStore;
    private final List<WordDictionary.Rule> pageRows = new ArrayList<>();
    private final PageModel pageModel = new PageModel();
    private final JTable wordTable = new JTable(pageModel);
    private final JTextField wordSearch = new JTextField();
    private final JComboBox<String> wordType = new JComboBox<>(new String[]{"全部类型", "问题词", "白名单"});
    private final JButton queryButton = new JButton("查询");
    private final JComboBox<Integer> pageSize = new JComboBox<>(new Integer[]{20, 50, 100, 200});
    private final JButton previousPage = new JButton("上一页"), nextPage = new JButton("下一页");
    private final JLabel wordCount = UiTheme.muted("0 条规则");
    private final JTextArea requirements = new JTextArea(4, 45);
    private final JTextField endpoint = new JTextField(), modelName = new JTextField();
    private final JPasswordField apiKey = new JPasswordField();
    /** 当前编辑的词库草稿范围；null 表示尚未绑定。 */
    private String wordProfile;
    private int pageIndex;
    /** 已确认生效的筛选条件，点击“查询”或回车后更新。 */
    private String appliedSearch = "", appliedType = "";
    private String sortColumn = "ordinal";
    private boolean sortAscending = true;
    /** 分页刷新后需要选中的规则 ID。 */
    private String pendingSelectId;
    private int dictionarySeedVersion;
    private String loadedEncryptedApiKey = "";
    private final JSpinner timeout = new JSpinner(new SpinnerNumberModel(30, 1, 300, 1));
    private final JSpinner characters = new JSpinner(new SpinnerNumberModel(20000, 1000, 100000, 1000));
    private final JSpinner requests = new JSpinner(new SpinnerNumberModel(1000, 1, 100000, 100));
    private final JSpinner outputTokens = new JSpinner(new SpinnerNumberModel(512, 128, 32768, 128));
    private final JSpinner temperature = new JSpinner(new SpinnerNumberModel(0.7, 0.0, 2.0, 0.1));

    public TextDetectionSettingsPanel() {
        this(new DetectWordStore(AppDatabase.defaultDatabase()), false);
    }

    /**
     * 供测试注入独立词库存储；immediate 为 true 时立即以默认词库为底稿显示第一页。
     *
     * @author zanghaibin
     */
    TextDetectionSettingsPanel(DetectWordStore wordStore, boolean immediate) {
        super(new BorderLayout(8, 8));
        this.wordStore = wordStore;
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        JPanel modeCard = UiTheme.card(new BorderLayout(0, 8));
        modeCard.add(UiTheme.title("检测方式", 16), BorderLayout.NORTH);
        JPanel switches = new JPanel(new FlowLayout(FlowLayout.LEFT, 20, 0));
        switches.add(dictionary); switches.add(model);
        modeCard.add(switches, BorderLayout.CENTER);
        //modeCard.add(UiTheme.muted("可单独或同时启用；全部取消即关闭检测。白名单统一在词库中管理，对两种检测均生效。"), BorderLayout.SOUTH);
        UiTheme.transparentPanels(modeCard); add(modeCard, BorderLayout.NORTH);
        JPanel dictionaryPanel = UiTheme.card(new BorderLayout(0, 10));
        JPanel heading = new JPanel(new BorderLayout());
        heading.add(UiTheme.title("检测词库", 16), BorderLayout.WEST);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        JButton load = new JButton("导入 CSV"), save = new JButton("导出 CSV");
        JButton add = new JButton("新增规则"), remove = new JButton("删除所选");
        add.addActionListener(e -> addRule());
        remove.addActionListener(e -> {
            commitWordEdit();
            int[] selected = wordTable.getSelectedRows();
            if (selected.length == 0 || wordProfile == null) return;
            List<String> ids = new ArrayList<>();
            for (int row : selected) if (row < pageRows.size()) ids.add(pageRows.get(row).id());
            try {
                wordStore.delete(wordProfile, ids);
                refreshPage();
            } catch (java.io.IOException ex) {
                io.github.xunlian.util.AppLog.error("TextDetectionSettingsPanel 操作异常", ex);
                JOptionPane.showMessageDialog(this, "删除规则失败：" + ex.getMessage());
            }
        });
        load.addActionListener(e -> csv(false)); save.addActionListener(e -> csv(true));
        buttons.add(add); buttons.add(remove); buttons.add(load); buttons.add(save);
        UiTheme.alignControls(buttons); heading.add(buttons, BorderLayout.EAST);
        JPanel intro = new JPanel(new BorderLayout(0, 6)); intro.add(heading, BorderLayout.NORTH);
        JPanel filters = new JPanel(new BorderLayout(8, 0));
        JPanel selectors = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        selectors.add(new JLabel("类型")); selectors.add(wordType);
        filters.add(selectors, BorderLayout.WEST);
        wordSearch.putClientProperty("JTextField.placeholderText", "搜索关键字、修改建议、建议说明或错误类型，回车或点击查询生效");
        wordSearch.setPreferredSize(new Dimension(180, 34));
        filters.add(wordSearch, BorderLayout.CENTER);
        JPanel searchActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        UiTheme.primary(queryButton);
        searchActions.add(queryButton);
        filters.add(searchActions, BorderLayout.EAST);
        UiTheme.alignControls(selectors); UiTheme.alignControls(searchActions); intro.add(filters, BorderLayout.SOUTH);
        dictionaryPanel.add(intro, BorderLayout.NORTH);
        wordTable.setRowHeight(34); wordTable.setAutoCreateRowSorter(false);
        wordTable.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        wordTable.removeColumn(wordTable.getColumnModel().getColumn(7));
        for (int column : new int[]{2, 3, 6}) {
            var tableColumn = wordTable.getColumnModel().getColumn(wordTable.convertColumnIndexToView(column));
            tableColumn.setCellRenderer(new CodeRenderer());
            String[] choices = column == 2 ? new String[]{"问题词", "白名单"}
                    : column == 3 ? new String[]{"", "错别字", "敏感词"} : new String[]{"", "一般", "严重"};
            tableColumn.setCellEditor(new CodeEditor(choices));
        }
        wordTable.removeColumn(wordTable.getColumnModel().getColumn(0));
        int[] widths = {150, 100, 100, 150, 500, 90};
        for (int i = 0; i < widths.length; i++) wordTable.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        TableRowActions.install(wordTable, 8,
                row -> row < pageRows.size() ? pageRows.get(row).id() : null,
                new TableRowActions.Action("编辑", row -> {
                    if (row < pageRows.size()) editRule(pageRows.get(row));
                }),
                new TableRowActions.Action("删除", row -> {
                    if (row >= pageRows.size()) return;
                    WordDictionary.Rule target = pageRows.get(row);
                    if (JOptionPane.showConfirmDialog(this, "删除规则“" + target.word() + "”？",
                            "删除词库规则", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) {
                        try {
                            wordStore.delete(ensureDraft(), List.of(target.id()));
                            refreshPage();
                        } catch (java.io.IOException ex) {
                            io.github.xunlian.util.AppLog.error("TextDetectionSettingsPanel 操作异常", ex);
                            JOptionPane.showMessageDialog(this, "删除规则失败：" + ex.getMessage());
                        }
                    }
                }));
        dictionaryPanel.add(new JScrollPane(wordTable), BorderLayout.CENTER);
        JPanel footer = new JPanel(new BorderLayout()); footer.add(wordCount, BorderLayout.WEST);
        JButton examples = new JButton("补充内置词库"); UiTheme.textButton(examples);
        examples.addActionListener(e -> {
            try {
                commitWordEdit();
                String profile = ensureDraft();
                var current = new ArrayList<>(wordStore.load(profile));
                java.util.Set<String> keys = new java.util.HashSet<>();
                for (var rule : current) keys.add(rule.word() + "\0" + rule.detectType());
                for (var rule : WordDictionary.parse(WordDictionary.defaults()))
                    if (keys.add(rule.word() + "\0" + rule.detectType())) current.add(rule);
                wordStore.save(profile, current);
                filterWords();
            } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("TextDetectionSettingsPanel 操作异常", ex);
                JOptionPane.showMessageDialog(this, "补充词库失败：" + ex.getMessage());
            }
        });
        JPanel paging = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        paging.add(examples); paging.add(new JLabel("每页")); paging.add(pageSize);
        paging.add(previousPage); paging.add(nextPage); UiTheme.alignControls(paging);
        footer.add(paging, BorderLayout.EAST); dictionaryPanel.add(footer, BorderLayout.SOUTH);
        pageSize.setSelectedItem(50);
        previousPage.addActionListener(e -> { commitWordEdit(); pageIndex--; refreshPage(); });
        nextPage.addActionListener(e -> { commitWordEdit(); pageIndex++; refreshPage(); });
        pageSize.addActionListener(e -> { commitWordEdit(); pageIndex = 0; refreshPage(); });
        // 关键字与类型筛选不实时查询，点击“查询”或在搜索框回车后才执行。
        queryButton.addActionListener(e -> filterWords());
        wordSearch.addActionListener(e -> filterWords());
        wordTable.getTableHeader().addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                int column = wordTable.columnAtPoint(e.getPoint());
                if (column < 0) return;
                commitWordEdit();
                String candidate = SORTABLE_MODEL_COLUMNS.get(wordTable.convertColumnIndexToModel(column));
                if (candidate == null) return;
                if (candidate.equals(sortColumn)) sortAscending = !sortAscending;
                else { sortColumn = candidate; sortAscending = true; }
                pageIndex = 0;
                refreshPage();
            }
        });
        UiTheme.transparentPanels(dictionaryPanel);
        tabs.addTab("词库配置", dictionaryPanel);
        JButton test = new JButton("测试模型接口");
        JPanel modelPanel = new JPanel(new GridBagLayout());
        addModelField(modelPanel, "完整接口地址（含 /chat/completions）", endpoint, 0, 0, 2);
        addModelField(modelPanel, "模型名称", modelName, 0, 1, 1);
        addModelField(modelPanel, "API Key（无鉴权可留空）", apiKey, 1, 1, 1);
        addModelField(modelPanel, "超时（秒）", timeout, 0, 2, 1);
        addModelField(modelPanel, "每个快照的模型字符上限", characters, 1, 2, 1);
        addModelField(modelPanel, "单站模型请求上限（缓存不计）", requests, 0, 3, 1);
        addModelField(modelPanel, "输出 Token 上限（max_tokens）", outputTokens, 1, 3, 1);
        addModelField(modelPanel, "温度（temperature）", temperature, 0, 4, 1);
        JPanel testActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        testActions.add(test);
        addModelField(modelPanel, "接口验证", testActions, 1, 4, 1);
        addModelField(modelPanel, "检测要求", new JScrollPane(requirements), 0, 5, 2);
        GridBagConstraints spacer = new GridBagConstraints();
        spacer.gridy = 6; spacer.weighty = 1;
        modelPanel.add(Box.createVerticalGlue(), spacer);
        requirements.setLineWrap(true); requirements.setWrapStyleWord(true);
        JPanel modelCard = UiTheme.card(new BorderLayout(0, 10));
        JPanel modelHeading = new JPanel(new BorderLayout(0, 6));
        modelHeading.add(UiTheme.title("模型服务", 16), BorderLayout.NORTH);
        modelHeading.add(UiTheme.muted("使用兼容 Chat Completions 的接口；仅发送站内脱敏文本。"), BorderLayout.SOUTH);
        modelCard.add(modelHeading, BorderLayout.NORTH);
        JScrollPane modelScroll = new JScrollPane(modelPanel);
        modelScroll.setBorder(BorderFactory.createEmptyBorder());
        modelScroll.getVerticalScrollBar().setUnitIncrement(20);
        modelCard.add(modelScroll, BorderLayout.CENTER);
        UiTheme.transparentPanels(modelCard);
        tabs.addTab("模型配置", modelCard);
        test.addActionListener(e -> {
            TextDetectionConfig c;
            try { c = config(); c.modelEnabled = true; c.dictionaryEnabled = false; c.validate(); }
            catch (IllegalArgumentException ex) { JOptionPane.showMessageDialog(this, ex.getMessage()); return; }
            test.setEnabled(false);
            new SwingWorker<io.github.xunlian.model.TextScan, Void>() {
                @Override protected io.github.xunlian.model.TextScan doInBackground() {
                    return new io.github.xunlian.text.TextDetectionEngine(c).inspect("<p>这是一段接口连通性测试文本。</p>",
                            "https://test.invalid/", "接口测试", false);
                }
                @Override protected void done() {
                    test.setEnabled(true);
                    try { UiTheme.showResultDetails(TextDetectionSettingsPanel.this, "模型接口测试结果", get().summary()); }
                    catch (Exception ex) { JOptionPane.showMessageDialog(TextDetectionSettingsPanel.this, "接口测试失败，请检查接口、模型和 API Key。"); }
                }
            }.execute();
        });
        add(tabs, BorderLayout.CENTER);
        dictionary.addActionListener(e -> { if (dictionary.isSelected()) tabs.setSelectedIndex(0); });
        model.addActionListener(e -> { if (model.isSelected()) tabs.setSelectedIndex(1); });
        applyDetectionSettings(new TextDetectionConfig());
        if (immediate)
            loadFrom(new TextDetectionConfig(), DetectWordStore.DEFAULT_PROFILE);
    }

    /** 将模型字段按两列排列，长文本字段横跨两列。 */
    private static void addModelField(JPanel form, String title, Component input,
            int column, int row, int span) {
        JPanel field = new JPanel(new BorderLayout(0, 6));
        JLabel label = new JLabel(title);
        label.setLabelFor(input);
        field.add(label, BorderLayout.NORTH);
        field.add(input, BorderLayout.CENTER);
        input.setMinimumSize(new Dimension(0, input.getPreferredSize().height));
        field.setMinimumSize(new Dimension(0, field.getPreferredSize().height));
        UiTheme.alignControls(field);
        GridBagConstraints constraints = new GridBagConstraints();
        constraints.gridx = column; constraints.gridy = row; constraints.gridwidth = span;
        constraints.weightx = span; constraints.fill = GridBagConstraints.HORIZONTAL;
        constraints.anchor = GridBagConstraints.NORTHWEST;
        constraints.insets = new Insets(0, column == 0 ? 0 : 10, 12, span == 2 ? 0 : column == 0 ? 10 : 0);
        form.add(field, constraints);
    }

    private static String label(Object value) {
        return WordDictionary.displayCode(java.util.Objects.toString(value, ""));
    }

    private static String code(Object value) {
        return switch (java.util.Objects.toString(value, "")) {
            case "问题词" -> "black";
            case "白名单" -> "red";
            case "错别字" -> "error";
            case "敏感词" -> "sensitive";
            case "一般" -> "general";
            case "严重" -> "grave";
            default -> java.util.Objects.toString(value, "");
        };
    }

    /** 读取规则在指定模型列上的字段值。 */
    private static Object wordField(WordDictionary.Rule rule, int column) {
        return switch (column) {
            case 0 -> rule.id();
            case 1 -> rule.word();
            case 2 -> rule.detectType();
            case 3 -> rule.category();
            case 4 -> rule.replacement();
            case 5 -> rule.description();
            case 6 -> rule.severity();
            default -> rule.host();
        };
    }

    /**
     * 将词库内部代码渲染为用户可读名称，并按纯文本显示单元格。
     * @author zanghaibin
     */
    private static final class CodeRenderer extends javax.swing.table.DefaultTableCellRenderer {
        @Override protected void setValue(Object value) {
            super.setValue(label(value));
            putClientProperty("html", null);
        }
    }

    /**
     * 以中文选项编辑词库枚举，提交时保留原始代码值。
     * @author zanghaibin
     */
    private static final class CodeEditor extends DefaultCellEditor {
        CodeEditor(String[] choices) { super(new JComboBox<>(choices)); }
        @Override public Component getTableCellEditorComponent(JTable table, Object value, boolean selected, int row, int column) {
            return super.getTableCellEditorComponent(table, label(value), selected, row, column);
        }
        @Override public Object getCellEditorValue() { return code(super.getCellEditorValue()); }
    }

    private void addRule() { editRule(null); }

    /** 弹窗编辑一条规则，确认后立即写入词库草稿；target 为 null 表示新增。 */
    private void editRule(WordDictionary.Rule target) {
        commitWordEdit();
        JTextField word = new JTextField();
        JComboBox<String> type = new JComboBox<>(new String[]{"问题词", "白名单"});
        JComboBox<String> errorType = new JComboBox<>(new String[]{"错别字", "敏感词", ""});
        JTextField suggestion = new JTextField();
        JTextArea description = new JTextArea(4, 28);
        description.setLineWrap(true); description.setWrapStyleWord(true);
        JComboBox<String> level = new JComboBox<>(new String[]{"一般", "严重", ""});
        JPanel form = UiTheme.settingsForm("关键字（必填）", word, "红黑类型", type,
                "错误类型", errorType, "修改建议", suggestion, "建议说明", new JScrollPane(description), "错误级别", level);
        JPanel content = new JPanel(new BorderLayout(0, 8));
        content.add(UiTheme.muted("问题词用于提示修改，白名单用于忽略命中。"), BorderLayout.NORTH);
        content.add(form, BorderLayout.CENTER);
        String id = target == null ? java.util.UUID.randomUUID().toString().replace("-", "") : target.id();
        String host = target == null ? "" : target.host();
        if (target != null) {
            word.setText(target.word());
            type.setSelectedItem(label(target.detectType()));
            errorType.setSelectedItem(label(target.category()));
            suggestion.setText(target.replacement());
            description.setText(target.description());
            level.setSelectedItem(label(target.severity()));
        }
        while (JOptionPane.showConfirmDialog(this, content, target == null ? "新增词库规则" : "编辑词库规则",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            var rule = new WordDictionary.Rule(id, word.getText().trim(), code(type.getSelectedItem()),
                    code(errorType.getSelectedItem()), suggestion.getText().trim(), description.getText().trim(), code(level.getSelectedItem()), host);
            try {
                WordDictionary.parse(WordDictionary.export(List.of(rule)));
                if (target == null) wordStore.insert(ensureDraft(), rule);
                else wordStore.update(ensureDraft(), rule);
                wordSearch.setText(""); wordType.setSelectedIndex(0);
                appliedSearch = ""; appliedType = "";
                // 新增规则追加到词库末尾，翻到最后一页展示；编辑后停留在当前页并重新选中。
                if (target == null) pageIndex = Integer.MAX_VALUE;
                pendingSelectId = id;
                refreshPage();
                return;
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(this, ex.getMessage(), "请检查规则内容", JOptionPane.WARNING_MESSAGE);
            } catch (java.io.IOException ex) {
                io.github.xunlian.util.AppLog.error("TextDetectionSettingsPanel 操作异常", ex);
                JOptionPane.showMessageDialog(this, "词库保存失败：" + ex.getMessage(), "保存失败", JOptionPane.WARNING_MESSAGE);
            }
        }
    }

    private void commitWordEdit() {
        if (wordTable.isEditing()) wordTable.getCellEditor().stopCellEditing();
    }

    /** 确认搜索框与类型筛选并重新查询；由“查询”按钮或搜索框回车触发。 */
    private void filterWords() {
        commitWordEdit();
        appliedSearch = wordSearch.getText().trim();
        appliedType = wordType.getSelectedIndex() == 0 ? "" : code(wordType.getSelectedItem());
        pageIndex = 0;
        refreshPage();
    }

    /** 从数据库读取当前页：过滤、排序与 LIMIT/OFFSET 均在数据库完成（物理分页）。 */
    private void refreshPage() {
        commitWordEdit();
        if (wordProfile == null) {
            pageRows.clear(); pageModel.fireTableDataChanged();
            previousPage.setEnabled(false); nextPage.setEnabled(false);
            return;
        }
        try {
            int size = (Integer) pageSize.getSelectedItem();
            long total = wordStore.count(wordProfile, "", "");
            long filtered = wordStore.count(wordProfile, appliedSearch, appliedType);
            int pages = (int) Math.max(1, (filtered + size - 1) / size);
            pageIndex = Math.max(0, Math.min(pageIndex, pages - 1));
            pageRows.clear();
            pageRows.addAll(wordStore.page(wordProfile, appliedSearch, appliedType, sortColumn, sortAscending, pageIndex * size, size));
            pageModel.fireTableDataChanged();
            wordCount.setText("共 " + total + " 条 · 匹配 " + filtered + " 条 · 第 " + (pageIndex + 1) + " / " + pages + " 页");
            previousPage.setEnabled(pageIndex > 0); nextPage.setEnabled(pageIndex + 1 < pages);
        } catch (java.io.IOException ex) {
            io.github.xunlian.util.AppLog.error("TextDetectionSettingsPanel 操作异常", ex);
            wordCount.setText("词库读取失败：" + ex.getMessage());
            pageRows.clear(); pageModel.fireTableDataChanged();
            previousPage.setEnabled(false); nextPage.setEnabled(false);
        }
        if (pendingSelectId != null) {
            for (int row = 0; row < pageRows.size(); row++) {
                if (pendingSelectId.equals(pageRows.get(row).id())) {
                    wordTable.setRowSelectionInterval(row, row);
                    wordTable.scrollRectToVisible(wordTable.getCellRect(row, 1, true));
                    break;
                }
            }
            pendingSelectId = null;
        }
    }

    /**
     * 当前页的表格模型，仅持有数据库返回的一页规则；编辑单元格会立即写回词库草稿。
     * @author zanghaibin
     */
    private final class PageModel extends javax.swing.table.AbstractTableModel {
        @Override public int getRowCount() { return pageRows.size(); }
        @Override public int getColumnCount() { return WORD_COLUMNS.length; }
        @Override public String getColumnName(int column) { return WORD_COLUMNS[column]; }
        @Override public Object getValueAt(int row, int column) {
            return column == 8 ? "" : wordField(pageRows.get(row), column);
        }
        @Override public boolean isCellEditable(int row, int column) { return column != 0 && column != 8; }
        @Override public void setValueAt(Object value, int row, int column) { updateWordCell(row, column, value); }
    }

    /** 单元格编辑提交：校验后立即更新词库草稿，失败时还原显示并提示。 */
    private void updateWordCell(int row, int column, Object value) {
        WordDictionary.Rule current = pageRows.get(row);
        String text = java.util.Objects.toString(value, "");
        WordDictionary.Rule updated = new WordDictionary.Rule(current.id(),
                column == 1 ? text : current.word(),
                column == 2 ? text : current.detectType(),
                column == 3 ? text : current.category(),
                column == 4 ? text : current.replacement(),
                column == 5 ? text : current.description(),
                column == 6 ? text : current.severity(),
                current.host());
        try {
            WordDictionary.parse(WordDictionary.export(List.of(updated)));
            wordStore.update(ensureDraft(), updated);
            pageRows.set(row, updated);
            pageModel.fireTableCellUpdated(row, column);
        } catch (Exception ex) {
            io.github.xunlian.util.AppLog.error("TextDetectionSettingsPanel 操作异常", ex);
            pageModel.fireTableCellUpdated(row, column);
            JOptionPane.showMessageDialog(this, ex.getMessage(), "请检查规则内容", JOptionPane.WARNING_MESSAGE);
        }
    }

    /** 以指定范围为底稿创建词库草稿并显示第一页；站点范围未配置时回退默认词库。 */
    private void bindWords(String sourceProfile, String rulesCsvFallback) {
        try {
            if (wordProfile != null) wordStore.dropProfile(wordProfile);
            wordProfile = null;
            String source = sourceProfile == null ? "" : sourceProfile.trim().toLowerCase(java.util.Locale.ROOT);
            if (!source.isEmpty() && !wordStore.exists(source)) source = DetectWordStore.DEFAULT_PROFILE;
            wordProfile = wordStore.copyAsDraft(source);
            // 数据库还没有底稿内容时（如全新环境），用配置内嵌词库初始化草稿。
            if (wordStore.count(wordProfile, "", "") == 0 && rulesCsvFallback != null && !rulesCsvFallback.isBlank())
                wordStore.saveCsv(wordProfile, rulesCsvFallback);
            filterWords();
        } catch (java.io.IOException ex) {
            io.github.xunlian.util.AppLog.error("TextDetectionSettingsPanel 操作异常", ex);
            wordProfile = null;
            pageRows.clear(); pageModel.fireTableDataChanged();
            wordCount.setText("词库加载失败：" + ex.getMessage());
            previousPage.setEnabled(false); nextPage.setEnabled(false);
        }
    }

    /** 确保已绑定词库草稿；未绑定时以默认词库为底稿创建。 */
    private String ensureDraft() throws java.io.IOException {
        if (wordProfile == null) {
            wordProfile = wordStore.copyAsDraft(DetectWordStore.DEFAULT_PROFILE);
            if (wordStore.count(wordProfile, "", "") == 0)
                wordStore.saveCsv(wordProfile, WordDictionary.defaults());
        }
        return wordProfile;
    }

    /** 释放面板持有的词库编辑草稿；编辑对话框关闭后调用，取消的修改不会落库。 */
    public void discardWordDraft() {
        if (wordProfile == null) return;
        try { wordStore.dropProfile(wordProfile); }
        catch (java.io.IOException ex) { io.github.xunlian.util.AppLog.error("TextDetectionSettingsPanel 操作异常", ex); }
        wordProfile = null;
        pageRows.clear();
        pageModel.fireTableDataChanged();
        previousPage.setEnabled(false); nextPage.setEnabled(false);
    }

    private void csv(boolean export) {
        JFileChooser chooser = new JFileChooser(); chooser.setSelectedFile(new java.io.File("text-dictionary.csv"));
        if ((export ? chooser.showSaveDialog(this) : chooser.showOpenDialog(this)) != JFileChooser.APPROVE_OPTION) return;
        try {
            if (export) {
                commitWordEdit();
                String content = wordStore.loadCsv(ensureDraft());
                if (chooser.getSelectedFile().exists() && JOptionPane.showConfirmDialog(this, "文件已存在，是否覆盖？", "导出词库", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
                Files.writeString(chooser.getSelectedFile().toPath(), content, StandardCharsets.UTF_8);
            } else {
                if (Files.size(chooser.getSelectedFile().toPath()) > 64_000_000) throw new IllegalArgumentException("词库文件过大");
                String content = Files.readString(chooser.getSelectedFile().toPath(), StandardCharsets.UTF_8);
                wordStore.saveCsv(ensureDraft(), content);
                filterWords();
            }
        } catch (Exception ex) { JOptionPane.showMessageDialog(this, "词库操作失败：" + ex.getMessage()); }
    }

    /** 加载检测参数，并以指定词库范围为底稿绑定编辑草稿。 */
    public void loadFrom(TextDetectionConfig c, String wordSourceProfile) {
        if (c == null) c = new TextDetectionConfig();
        c = c.copy(); c.migrateWhitelist();
        applyDetectionSettings(c);
        bindWords(wordSourceProfile, c.rulesCsv);
    }

    /** 加载检测参数并编辑默认词库。 */
    public void loadFrom(TextDetectionConfig c) {
        loadFrom(c, DetectWordStore.DEFAULT_PROFILE);
    }

    /** 仅应用检测方式与模型参数，不改变词库绑定。 */
    private void applyDetectionSettings(TextDetectionConfig c) {
        dictionary.setSelected(c.dictionaryEnabled); model.setSelected(c.modelEnabled);
        dictionarySeedVersion = c.dictionarySeedVersion;
        tabs.setSelectedIndex(c.modelEnabled && !c.dictionaryEnabled ? 1 : 0);
        endpoint.setText(c.endpoint); modelName.setText(c.model); requirements.setText(c.requirements);
        loadedEncryptedApiKey = c.encryptedApiKey;
        try { apiKey.setText(c.apiKey()); }
        catch (java.io.IOException ex) { apiKey.setText(""); JOptionPane.showMessageDialog(this, "无法读取已保存的 API Key，请重新填写并保存。"); }
        timeout.setValue(c.timeoutSeconds); characters.setValue(c.maxCharacters);
        requests.setValue(c.maxModelRequests);
        outputTokens.setValue(c.maxOutputTokens); temperature.setValue(c.temperature);
    }

    public TextDetectionConfig config() {
        try { timeout.commitEdit(); characters.commitEdit(); requests.commitEdit(); outputTokens.commitEdit(); temperature.commitEdit(); }
        catch (java.text.ParseException ex) { throw new IllegalArgumentException("请检查模型参数的数字格式"); }
        TextDetectionConfig c = new TextDetectionConfig(); c.dictionaryEnabled = dictionary.isSelected(); c.modelEnabled = model.isSelected();
        c.dictionarySeedVersion = dictionarySeedVersion;
        try { commitWordEdit(); c.rulesCsv = wordStore.loadCsv(ensureDraft()); }
        catch (java.io.IOException ex) { throw new IllegalArgumentException("读取词库失败：" + ex.getMessage()); }
        c.whitelist = ""; c.endpoint = endpoint.getText().trim(); c.model = modelName.getText().trim();
        c.encryptedApiKey = loadedEncryptedApiKey;
        char[] secret = apiKey.getPassword();
        try { c.setApiKey(new String(secret).trim()); }
        catch (java.io.IOException ex) { throw new IllegalArgumentException(ex.getMessage()); }
        finally { java.util.Arrays.fill(secret, '\0'); }
        c.requirements = requirements.getText(); c.timeoutSeconds = (Integer) timeout.getValue();
        c.maxOutputTokens = (Integer) outputTokens.getValue(); c.temperature = ((Number) temperature.getValue()).doubleValue();
        c.maxCharacters = (Integer) characters.getValue(); c.maxModelRequests = (Integer) requests.getValue(); c.validate(); return c;
    }
}
