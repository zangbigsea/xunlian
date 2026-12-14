package io.github.xunlian.ui;

import io.github.xunlian.storage.AppDatabase;
import io.github.xunlian.storage.SqlQueryRunner;

import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;

/**
 * 提供数据查询功能区：左侧表清单与表结构表格，右侧输入 SQL 在后台线程查询内置 H2 数据库。
 *
 * <p>仅允许只读查询语句，执行期间禁用按钮；结果按所选行数上限截断并显示行数与耗时。
 * 左侧表清单以表格显示表名与中文说明，双击表名生成 SELECT 语句，选中表名后下方显示
 * 列结构（含中文说明）；查询结果可整体或按选中行复制到剪贴板，也可导出为 Excel 可打开的
 * UTF-8 CSV 文件。
 *
 * @author zanghaibin
 */
public class SqlQueryPanel extends JPanel {
    private final JTextArea sqlArea = new JTextArea();
    private final JTable tableList = new JTable(new TableListModel());
    private final List<TableNode> tableNodes = new ArrayList<>();
    private final JTable structureTable = new JTable(new StructureTableModel());
    private final JLabel structureLabel = UiTheme.muted("选择表后显示列结构");
    private final JComboBox<Integer> limitBox = new JComboBox<>(new Integer[]{100, 500, 2000, 10000});
    private final JButton executeButton = new JButton("执行查询");
    private final JButton clearButton = new JButton("清空");
    private final JButton refreshButton = new JButton("刷新");
    private final JButton copyButton = new JButton("复制结果");
    private final JButton exportButton = new JButton("导出CSV");
    private final QueryTableModel model = new QueryTableModel();
    private final JTable resultTable = new JTable(model);
    private final JLabel statusLabel =
            UiTheme.muted("输入 SQL 后执行查询；仅支持 SELECT、WITH、VALUES 只读语句，可用 Ctrl+Enter 执行。");
    private boolean queryRunning;

    public SqlQueryPanel() {
        setLayout(new BorderLayout(0, 14));
        setBorder(BorderFactory.createEmptyBorder(16, 20, 16, 20));
        limitBox.setSelectedIndex(1);
        sqlArea.setRows(4);
        sqlArea.setMargin(new Insets(6, 10, 6, 10));
        sqlArea.setLineWrap(false);
        sqlArea.setToolTipText("支持 Ctrl+Enter 快捷执行；一次只能执行一条只读查询");

        // 左侧：表清单与表结构
        tableList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        tableList.getTableHeader().setReorderingAllowed(false);
        tableList.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) showSelectedStructure();
        });
        tableList.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent event) {
                if (event.getClickCount() != 2) return;
                int row = tableList.rowAtPoint(event.getPoint());
                if (row < 0 || row >= tableNodes.size()) return;
                sqlArea.setText("SELECT * FROM " + tableNodes.get(row).qualified()
                        + " LIMIT " + limitBox.getSelectedItem() + ";");
                sqlArea.requestFocusInWindow();
            }
        });
        int[] structureWidths = {92, 132, 88, 32, 56};
        for (int i = 0; i < structureWidths.length; i++)
            structureTable.getColumnModel().getColumn(i).setPreferredWidth(structureWidths[i]);
        structureTable.setAutoResizeMode(JTable.AUTO_RESIZE_NEXT_COLUMN);
        structureTable.getTableHeader().setReorderingAllowed(false);
        JPanel treeHeading = new JPanel(new BorderLayout(8, 0));
        treeHeading.add(UiTheme.title("表清单（双击查询）", 16), BorderLayout.WEST);
        JPanel treeActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        treeActions.add(refreshButton);
        treeHeading.add(treeActions, BorderLayout.EAST);
        JPanel structureCard = UiTheme.card(new BorderLayout(0, 6));
        structureCard.add(structureLabel, BorderLayout.NORTH);
        JScrollPane structureScroll = new JScrollPane(structureTable);
        structureScroll.setPreferredSize(new Dimension(380, 200));
        structureCard.add(structureScroll, BorderLayout.CENTER);
        JSplitPane treeSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                new JScrollPane(tableList), structureCard);
        treeSplit.setResizeWeight(0.5);
        treeSplit.setBorder(null);
        JPanel leftCard = UiTheme.card(new BorderLayout(0, 10));
        leftCard.add(treeHeading, BorderLayout.NORTH);
        leftCard.add(treeSplit, BorderLayout.CENTER);
        leftCard.setPreferredSize(new Dimension(420, 260));
        UiTheme.transparentPanels(leftCard);

        // 右侧：SQL 输入与查询结果
        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 8));
        UiTheme.primary(executeButton);
        toolbar.add(executeButton);
        toolbar.add(clearButton);
        toolbar.add(UiTheme.muted("行数上限"));
        toolbar.add(limitBox);
        UiTheme.alignControls(toolbar);

        JPanel heading = new JPanel(new BorderLayout());
        heading.add(UiTheme.title("数据查询", 17), BorderLayout.WEST);
        heading.add(UiTheme.muted("查询内置 H2 数据库 · 只读 · 结果按行数上限截断"), BorderLayout.EAST);
        JPanel sqlCard = UiTheme.card(new BorderLayout(0, 10));
        sqlCard.add(heading, BorderLayout.NORTH);
        sqlCard.add(new JScrollPane(sqlArea), BorderLayout.CENTER);
        sqlCard.add(toolbar, BorderLayout.SOUTH);

        resultTable.setRowSorter(new TableRowSorter<>(model));
        resultTable.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        JScrollPane resultScroll = new JScrollPane(resultTable);
        resultScroll.setBorder(BorderFactory.createEmptyBorder());
        JPanel resultActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        resultActions.add(copyButton);
        resultActions.add(exportButton);
        JPanel resultHeading = new JPanel(new BorderLayout());
        resultHeading.add(UiTheme.muted("查询结果 · 双击表名生成查询，双击列名复制列名"), BorderLayout.WEST);
        resultHeading.add(resultActions, BorderLayout.EAST);
        JPanel resultCard = UiTheme.card(new BorderLayout(0, 8));
        resultCard.add(resultHeading, BorderLayout.NORTH);
        resultCard.add(resultScroll, BorderLayout.CENTER);
        resultCard.add(statusLabel, BorderLayout.SOUTH);
        UiTheme.transparentPanels(resultCard);

        JPanel right = new JPanel(new BorderLayout(0, 14));
        right.add(sqlCard, BorderLayout.NORTH);
        right.add(resultCard, BorderLayout.CENTER);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftCard, right);
        split.setDividerLocation(420);
        split.setResizeWeight(0);
        add(split, BorderLayout.CENTER);

        executeButton.addActionListener(e -> runQuery());
        clearButton.addActionListener(e -> sqlArea.setText(""));
        refreshButton.addActionListener(e -> refreshTables());
        copyButton.addActionListener(e -> copyResults());
        exportButton.addActionListener(e -> exportResults());
        structureTable.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent event) {
                if (event.getClickCount() != 2) return;
                int row = structureTable.rowAtPoint(event.getPoint());
                if (row < 0) return;
                Object name = structureTable.getValueAt(row, 0);
                if (name != null) {
                    Toolkit.getDefaultToolkit().getSystemClipboard()
                            .setContents(new StringSelection(name.toString()), null);
                    setStatus("已复制列名 " + name + " 到剪贴板。", UiTheme.TEXT);
                }
            }
        });
        sqlArea.getInputMap().put(KeyStroke.getKeyStroke("ctrl ENTER"), "xunlian.execute");
        sqlArea.getActionMap().put("xunlian.execute", new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent event) {
                runQuery();
            }
        });
    }

    /**
     * 切换到本功能区或点击刷新时在后台重建表清单，避免阻塞界面线程。
     */
    public void refreshTables() {
        new SwingWorker<List<SqlQueryRunner.TableInfo>, Void>() {
            @Override
            protected List<SqlQueryRunner.TableInfo> doInBackground() throws Exception {
                return SqlQueryRunner.allTables(AppDatabase.defaultDatabase());
            }

            @Override
            protected void done() {
                try {
                    rebuildTableList(get());
                } catch (Exception ex) {
                    io.github.xunlian.util.AppLog.error("SqlQueryPanel 操作异常", ex);
                    setStatus("读取表清单失败：" + causeMessage(ex), UiTheme.RED);
                }
            }
        }.execute();
    }

    /**
     * 重建表清单表格并保留当前选中的表。
     */
    private void rebuildTableList(List<SqlQueryRunner.TableInfo> tables) {
        String selected = currentTableQualifiedName();
        TableListModel listModel = (TableListModel) tableList.getModel();
        listModel.setRowCount(0);
        tableNodes.clear();
        for (SqlQueryRunner.TableInfo table : tables) {
            TableNode node = new TableNode(table);
            tableNodes.add(node);
            listModel.addRow(new Object[]{node.name, SchemaLabels.table(node.name)});
        }
        if (selected == null) return;
        for (int row = 0; row < tableNodes.size(); row++) {
            if (tableNodes.get(row).qualified().equals(selected)) {
                tableList.setRowSelectionInterval(row, row);
                tableList.scrollRectToVisible(tableList.getCellRect(row, 0, true));
                break;
            }
        }
    }

    private String currentTableQualifiedName() {
        int row = tableList.getSelectedRow();
        if (row < 0 || row >= tableNodes.size()) return null;
        return tableNodes.get(row).qualified();
    }

    /**
     * 选中表后后台读取列结构并显示。
     */
    private void showSelectedStructure() {
        int row = tableList.getSelectedRow();
        if (row < 0 || row >= tableNodes.size()) return;
        TableNode table = tableNodes.get(row);
        String qualified = table.qualified();
        structureLabel.setText("表结构：" + qualified + "（读取中…）");
        structureLabel.setForeground(UiTheme.MUTED);
        new SwingWorker<List<SqlQueryRunner.ColumnInfo>, Void>() {
            @Override
            protected List<SqlQueryRunner.ColumnInfo> doInBackground() throws Exception {
                return SqlQueryRunner.columns(AppDatabase.defaultDatabase(), table.schema, table.name);
            }

            @Override
            protected void done() {
                try {
                    List<SqlQueryRunner.ColumnInfo> columns = get();
                    StructureTableModel structure = (StructureTableModel) structureTable.getModel();
                    structure.setRowCount(0);
                    for (SqlQueryRunner.ColumnInfo column : columns)
                        structure.addRow(new Object[]{column.name(),
                                SchemaLabels.column(table.name, column.name()), column.typeName(),
                                column.nullable() ? "是" : "否", column.defaultValue()});
                    structureLabel.setText("表结构：" + qualified + " · 共 " + columns.size() + " 列");
                } catch (Exception ex) {
                    io.github.xunlian.util.AppLog.error("SqlQueryPanel 操作异常", ex);
                    structureLabel.setText("读取表结构失败：" + causeMessage(ex));
                    structureLabel.setForeground(UiTheme.RED);
                }
            }
        }.execute();
    }

    private void runQuery() {
        String sql = sqlArea.getText().trim();
        if (queryRunning) return;
        if (sql.isEmpty()) {
            setStatus("请输入要执行的 SQL 查询语句。", UiTheme.AMBER);
            return;
        }
        queryRunning = true;
        executeButton.setEnabled(false);
        int limit = (Integer) limitBox.getSelectedItem();
        setStatus("正在查询…", UiTheme.MUTED);
        new SwingWorker<SqlQueryRunner.Result, Void>() {
            @Override
            protected SqlQueryRunner.Result doInBackground() throws Exception {
                return SqlQueryRunner.execute(AppDatabase.defaultDatabase(), sql, limit);
            }

            @Override
            protected void done() {
                queryRunning = false;
                executeButton.setEnabled(true);
                try {
                    showResult(get(), limit);
                } catch (Exception ex) {
                    io.github.xunlian.util.AppLog.error("SqlQueryPanel 操作异常", cause(ex));
                    setStatus("查询失败：" + causeMessage(ex), UiTheme.RED);
                }
            }
        }.execute();
    }

    private void showResult(SqlQueryRunner.Result result, int limit) {
        model.setColumnIdentifiers(result.columns().toArray());
        model.setRowCount(0);
        for (List<String> row : result.rows()) model.addRow(row.toArray());
        String message = "返回 " + result.rows().size() + " 行，耗时 " + result.elapsedMillis() + " ms。";
        if (result.truncated()) message += " 已达到行数上限 " + limit + "，结果可能被截断。";
        setStatus(message, UiTheme.TEXT);
    }

    /**
     * 将选中行或全部结果以制表符分隔复制到剪贴板，可直接粘贴到表格软件。
     */
    private void copyResults() {
        List<List<String>> lines = resultLines();
        if (lines == null || lines.isEmpty()) {
            setStatus("当前没有可复制的查询结果。", UiTheme.AMBER);
            return;
        }
        StringBuilder text = new StringBuilder();
        for (List<String> line : lines)
            text.append(String.join("\t", line.stream().map(this::plain).toList())).append("\r\n");
        Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(text.toString()), null);
        setStatus("已复制 " + (lines.size() - 1) + " 行结果到剪贴板（含表头）。", UiTheme.TEXT);
    }

    /**
     * 将选中行或全部结果导出为 UTF-8（带 BOM）CSV，Excel 可直接打开。
     */
    private void exportResults() {
        List<List<String>> lines = resultLines();
        if (lines == null || lines.isEmpty()) {
            setStatus("当前没有可导出的查询结果。", UiTheme.AMBER);
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new File("查询结果_"
                + new SimpleDateFormat("yyyyMMdd_HHmm").format(new Date()) + ".csv"));
        chooser.setFileFilter(new FileNameExtensionFilter("CSV 文件(Excel 可打开)", "csv"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File file = chooser.getSelectedFile();
        if (!file.getName().toLowerCase().endsWith(".csv"))
            file = new File(file.getParentFile(), file.getName() + ".csv");
        try (var writer = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8)) {
            writer.write('\uFEFF'); // BOM，让 Excel 正确识别 UTF-8 中文
            for (List<String> line : lines) {
                writer.write(line.stream().map(this::csvCell).collect(java.util.stream.Collectors.joining(",")));
                writer.write("\r\n");
            }
        } catch (Exception ex) {
            io.github.xunlian.util.AppLog.error("SqlQueryPanel 操作异常", ex);
            setStatus("导出失败：" + ex.getMessage(), UiTheme.RED);
            return;
        }
        setStatus("已导出 " + (lines.size() - 1) + " 行到 " + file.getAbsolutePath() + "。", UiTheme.TEXT);
    }

    /**
     * 取当前结果的表头与各行；有选中行时仅取选中行。
     */
    private List<List<String>> resultLines() {
        if (model.getRowCount() == 0) return null;
        List<String> header = new ArrayList<>();
        for (int column = 0; column < model.getColumnCount(); column++)
            header.add(String.valueOf(model.getColumnName(column)));
        List<List<String>> lines = new ArrayList<>();
        lines.add(header);
        int[] selected = resultTable.getSelectedRows();
        if (selected.length == 0) {
            for (int row = 0; row < model.getRowCount(); row++) lines.add(modelRow(row));
        } else {
            for (int viewRow : selected) lines.add(modelRow(resultTable.convertRowIndexToModel(viewRow)));
        }
        return lines;
    }

    private List<String> modelRow(int row) {
        List<String> line = new ArrayList<>();
        for (int column = 0; column < model.getColumnCount(); column++) {
            Object value = model.getValueAt(row, column);
            line.add(value == null ? "" : value.toString());
        }
        return line;
    }

    /**
     * 剪贴板文本中的制表符和换行替换为空格，保持行列结构。
     */
    private String plain(String value) {
        return value.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ');
    }

    /**
     * CSV 单元格按需加引号，内部引号加倍转义。
     */
    private String csvCell(String value) {
        if (value.indexOf(',') < 0 && value.indexOf('"') < 0
                && value.indexOf('\r') < 0 && value.indexOf('\n') < 0) return value;
        return '"' + value.replace("\"", "\"\"") + '"';
    }

    private void setStatus(String text, Color color) {
        statusLabel.setText(text);
        statusLabel.setForeground(color);
    }

    private static Throwable cause(Exception ex) {
        return ex instanceof java.util.concurrent.ExecutionException ? ex.getCause() : ex;
    }

    private static String causeMessage(Exception ex) {
        return cause(ex).getMessage();
    }

    /**
     * 表清单中的表节点，携带所属模式与表名。
     *
     * @author zanghaibin
     */
    private static class TableNode {
        final String schema;
        final String name;

        TableNode(SqlQueryRunner.TableInfo table) {
            this.schema = table.schema();
            this.name = table.name();
        }

        String qualified() {
            return "PUBLIC".equals(schema) ? name : schema + "." + name;
        }
    }

    /**
     * 表清单表格模型，展示表名与中文说明。
     *
     * @author zanghaibin
     */
    private static class TableListModel extends DefaultTableModel {
        private static final String[] COLUMNS = {"表名", "说明"};

        TableListModel() {
            super(COLUMNS, 0);
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    }

    /**
     * 只读展示查询结果，禁止在表格中编辑数据。
     *
     * @author zanghaibin
     */
    private static class QueryTableModel extends DefaultTableModel {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }

        @Override
        public Class<?> getColumnClass(int columnIndex) {
            return String.class;
        }
    }

    /**
     * 只读展示选中表的列结构。
     *
     * @author zanghaibin
     */
    private static class StructureTableModel extends DefaultTableModel {
        private static final String[] COLUMNS = {"列名", "说明", "类型", "可空", "默认值"};

        StructureTableModel() {
            super(COLUMNS, 0);
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    }
}
