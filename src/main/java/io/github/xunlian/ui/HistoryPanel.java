package io.github.xunlian.ui;

import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.report.ReportExporter;
import io.github.xunlian.storage.ScanHistoryStore;

import java.awt.*;
import java.awt.event.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.List;

import javax.swing.*;
import javax.swing.event.*;
import javax.swing.table.*;

/**
 * 分页展示持久化检测历史，在独立只读窗口中筛选详情并导出报告，保留当前检测现场。
 *
 * @author zanghaibin
 */
public final class HistoryPanel extends JPanel {
    private final ScanHistoryStore store;
    private final java.util.function.BiConsumer<ScanHistoryStore.Entry, ScanHistoryStore.Snapshot> recheck;

    private final DefaultTableModel model =
            new DefaultTableModel(
                    new String[] {"开始时间（北京）", "任务名称", "类型", "状态", "已检查", "失效", "警告", "敏感信息", "错敏词", "操作"}, 0) {
                @Override
                public boolean isCellEditable(int row, int column) {
                    return column == 9 && !loading && !openingResult && !clearing;
                }

                @Override
                public Class<?> getColumnClass(int column) {
                    return column >= 4 && column <= 8 ? Integer.class : String.class;
                }
            };
    private final JTable table = new JTable(model) {
        @Override public Component prepareRenderer(TableCellRenderer renderer, int row, int column) {
            Component cell = super.prepareRenderer(renderer, row, column);
            if (!isRowSelected(row)) cell.setBackground(isBaseline(entries.get(convertRowIndexToModel(row)))
                    ? new Color(0xEAF2FF) : row % 2 == 0 ? Color.WHITE : new Color(0xF8FAFD));
            return cell;
        }
    };
    private final JLabel status = new JLabel("检测结束后自动保存；历史详情独立打开，不影响当前检测。");
    private final JButton refresh = new JButton("刷新"),
            previous = new JButton("上一页"),
            next = new JButton("下一页");
    private List<ScanHistoryStore.Entry> entries = List.of();
    private int offset;
    private boolean hasNext;
    private boolean clearing;
    private boolean applicationBusy;
    private final java.util.function.BooleanSupplier beginClear;
    private final Runnable endClear;
    java.util.function.Predicate<ScanHistoryStore.Entry> confirmDelete = this::confirmDeleteEntry;
    private final java.util.List<JDialog> detailWindows = new java.util.ArrayList<>();
    private java.util.function.Consumer<ScanHistoryStore.Entry> resumeScan;
    private final JButton resumeButton = new JButton("恢复扫描…");
    public void onResume(java.util.function.Consumer<ScanHistoryStore.Entry> callback) {
        resumeScan = callback; resumeButton.setVisible(callback != null);
    }
    private final JButton clearHistory = new JButton("清除历史数据");
    private boolean loading;
    private boolean openingResult;
    private ScanHistoryStore.Entry comparisonBaseline;
    private final java.util.Map<String, ScanHistoryStore.ComparisonScope> comparisonScopes = new java.util.HashMap<>();
    private final JButton clearBaseline = new JButton("清除基准");
    private final JLabel comparisonLabel = new JLabel("尚未设置对比基准");
    private final JButton setBaseline = new JButton("设为对比基准"), compare = new JButton("与基准对比…");

    public HistoryPanel(ScanHistoryStore store) {
        this(store, null);
    }

    public HistoryPanel(ScanHistoryStore store,
            java.util.function.BiConsumer<ScanHistoryStore.Entry, ScanHistoryStore.Snapshot> recheck) {
        this(store, recheck, () -> true, () -> {});
    }

    public HistoryPanel(ScanHistoryStore store,
            java.util.function.BiConsumer<ScanHistoryStore.Entry, ScanHistoryStore.Snapshot> recheck,
            java.util.function.BooleanSupplier beginClear, Runnable endClear) {
        super(new BorderLayout(10, 10));
        this.beginClear = beginClear;
        this.endClear = endClear;
        this.store = store;
        this.recheck = recheck;
        setBorder(BorderFactory.createEmptyBorder(16, 20, 16, 20));
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        for (JButton button : new JButton[] {refresh, previous, next}) actions.add(button);
        setBaseline.setToolTipText("选择一条历史设为基准，再选择另一条对比；翻页后仍保留基准");
        setBaseline.addActionListener(e -> {
            if (loading || clearing || openingResult) return;
            int row = table.getSelectedRow();
            if (row < 0) { JOptionPane.showMessageDialog(this, "请先选择基准历史。"); return; }
            comparisonBaseline = entries.get(table.convertRowIndexToModel(row));
            updateBaseline();
        });
        compare.addActionListener(e -> compareSelected());
        actions.add(clearHistory);
        resumeButton.setVisible(false);
        resumeButton.addActionListener(e -> {
            int row = table.getSelectedRow();
            if (row < 0 || resumeScan == null) { JOptionPane.showMessageDialog(this, "请选择有断点的历史记录。"); return; }
            var entry = entries.get(table.convertRowIndexToModel(row));
            if (!entry.state().equals("已暂停") && !entry.state().equals("异常中断（可恢复）")) {
                JOptionPane.showMessageDialog(this, "仅已暂停或异常中断（可恢复）的任务可以恢复。"); return;
            }
            resumeScan.accept(entry);
        });
        clearHistory.setToolTipText("永久删除全部数据库扫描历史、链接明细及恢复断点，需要两次确认；检测期间不可用。");
        clearHistory.addActionListener(e -> clearHistory());
        JPanel toolbar = new JPanel(new BorderLayout(12, 0));
        toolbar.add(actions, BorderLayout.WEST);
        comparisonLabel.setHorizontalAlignment(SwingConstants.RIGHT);
        comparisonLabel.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 6));
        JPanel baselineArea = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        baselineArea.add(comparisonLabel);
        UiTheme.textButton(clearBaseline);
        clearBaseline.setVisible(false);
        clearBaseline.addActionListener(e -> {
            if (table.isEditing()) table.getCellEditor().cancelCellEditing();
            comparisonBaseline = null; updateBaseline();
        });
        baselineArea.add(clearBaseline);
        toolbar.add(baselineArea, BorderLayout.EAST);
        add(toolbar, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(status, BorderLayout.SOUTH);
        table.setAutoCreateRowSorter(true);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(34);
        configureHistoryTable();
        refresh.addActionListener(e -> refresh());
        previous.addActionListener(
                e -> {
                    offset = Math.max(0, offset - 100);
                    refresh();
                });
        next.addActionListener(
                e -> {
                    offset += 100;
                    refresh();
                });
        table.addMouseListener(
                new MouseAdapter() {
                    @Override
                    public void mouseClicked(MouseEvent e) {
                        if (e.getClickCount() == 2 && table.columnAtPoint(e.getPoint()) != 9)
                            openSelected();
                    }
                });
        refresh();
    }

    public void refresh() {
        if (loading || clearing) return;
        if (table.isEditing()) table.getCellEditor().cancelCellEditing();
        loading = true;
        setActions(false);
        new SwingWorker<List<ScanHistoryStore.Entry>, Void>() {
            private java.util.Map<String, ScanHistoryStore.ComparisonScope> scopes;
            @Override
            protected List<ScanHistoryStore.Entry> doInBackground() throws Exception {
                var rows = store.list(offset, 101);
                scopes = store.comparisonScopes(rows);
                return rows;
            }

            @Override
            protected void done() {
                try {
                    var rows = get();
                    comparisonScopes.putAll(scopes);
                    hasNext = rows.size() > 100;
                    next.setEnabled(hasNext);
                    entries = List.copyOf(rows.subList(0, Math.min(100, rows.size())));
                    model.setRowCount(0);
                    var format =
                            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                                    .withZone(ZoneId.of("Asia/Shanghai"));
                    for (var r : entries)
                        model.addRow(
                                new Object[] {
                                    format.format(Instant.ofEpochMilli(r.started())),
                                    r.name(),
                                    r.kind(),
                                    r.state(),
                                    r.checked(),
                                    r.broken(),
                                    r.warn(),
                                    r.sensitiveCount(),
                                    r.textCount(),
                                    "查看结果"
                                });
                    status.setText(
                            "第 "
                                    + (offset / 100 + 1)
                                    + " 页 · 本页 "
                                    + entries.size()
                                    + " 次检测；点击行内“查看结果”查看详情，旧记录不受新检测影响。");
                } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("HistoryPanel 操作异常", ex);
                    status.setText("加载失败：" + reason(ex));
                    next.setEnabled(false);
                } finally {
                    loading = false;
                    refresh.setEnabled(true);
                    previous.setEnabled(offset > 0);
                    setApplicationBusy(applicationBusy);
                }
            }
        }.execute();
    }

    public void setApplicationBusy(boolean busy) {
        applicationBusy = busy;
        setBaseline.setEnabled(!clearing && !loading && !openingResult);
        compare.setEnabled(!clearing && !loading && !openingResult);
        resumeButton.setEnabled(!busy && !clearing && !loading && !openingResult);
        clearHistory.setEnabled(!busy && !clearing && !loading && !openingResult);
        table.repaint();
    }

    private boolean confirmDeleteEntry(ScanHistoryStore.Entry entry) {
        Object[] choices = {"取消", "确认删除"};
        String time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                .withZone(ZoneId.of("Asia/Shanghai"))
                .format(Instant.ofEpochMilli(entry.started()));
        String message = "确定永久删除历史记录“" + entry.name() + "”（" + time + "）？\n"
                + "将同时删除该次扫描的链接明细、本次人工判断及可恢复断点，无法撤销。";
        return JOptionPane.showOptionDialog(this, message, "删除历史记录",
                JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, choices, choices[0]) == 1;
    }

    private void deleteEntry(ScanHistoryStore.Entry entry) {
        if (entry == null || clearing || loading || openingResult || applicationBusy) return;
        if ("检测中".equals(entry.state()) || "已暂停".equals(entry.state())) {
            JOptionPane.showMessageDialog(this, "正在检测或已暂停的记录不可删除，请先停止或完成检测。");
            return;
        }
        if (!beginClear.getAsBoolean()) return;
        clearing = true;
        setActions(false);
        setApplicationBusy(applicationBusy);
        boolean submitted = false;
        try {
            if (!confirmDelete.test(entry)) return;
            boolean lastOnPage = entries.size() <= 1 && offset > 0;
            new SwingWorker<Void, Void>() {
                @Override
                protected Void doInBackground() throws Exception {
                    store.delete(entry.id());
                    io.github.xunlian.storage.ManualReviewStore.defaultStore().forgetRunRules(entry.id());
                    return null;
                }

                @Override
                protected void done() {
                    try {
                        get();
                        closeDetailWindows(entry.id());
                        comparisonScopes.remove(entry.id());
                        if (isBaseline(entry)) {
                            comparisonBaseline = null;
                            updateBaseline();
                        }
                        if (lastOnPage) offset = Math.max(0, offset - 100);
                        status.setText("已删除历史记录：" + entry.name());
                    } catch (Exception ex) {
                        io.github.xunlian.util.AppLog.error("HistoryPanel 删除历史失败", ex);
                        JOptionPane.showMessageDialog(HistoryPanel.this,
                                "删除失败：" + reason(ex), "删除历史记录", JOptionPane.ERROR_MESSAGE);
                    } finally {
                        clearing = false;
                        endClear.run();
                        setApplicationBusy(applicationBusy);
                        refresh();
                    }
                }
            }.execute();
            submitted = true;
        } finally {
            if (!submitted) {
                clearing = false;
                endClear.run();
                refresh.setEnabled(!loading);
                previous.setEnabled(!loading && offset > 0);
                next.setEnabled(!loading && hasNext);
                setApplicationBusy(applicationBusy);
            }
        }
    }

    private void closeDetailWindows(String runId) {
        var iterator = detailWindows.iterator();
        while (iterator.hasNext()) {
            JDialog dialog = iterator.next();
            if (!dialog.isDisplayable()) {
                iterator.remove();
                continue;
            }
            Object ids = dialog.getRootPane().getClientProperty("history.runIds");
            if (ids instanceof java.util.Collection<?> collection && collection.contains(runId)) {
                dialog.dispose();
                iterator.remove();
            }
        }
    }

    private void clearHistory() {
        if (clearing || loading || openingResult || !beginClear.getAsBoolean()) return;
        clearing = true;
        setActions(false);
        clearHistory.setEnabled(false);
        boolean submitted = false;
        try {
            Object[] choices = {"取消", "继续清除"};
            if (JOptionPane.showOptionDialog(this,
                    "将永久删除所有扫描历史、数据库链接明细及可恢复断点，无法撤销。\n"
                    + "本次扫描的人工判断及流水会删除；后续扫描规则、网址库、配置、已导出报告及日志会保留。",
                    "清除历史数据 · 第一次确认", JOptionPane.DEFAULT_OPTION,
                    JOptionPane.WARNING_MESSAGE, null, choices, choices[0]) != 1) return;
            String phrase = JOptionPane.showInputDialog(this,
                    "第二次确认：请输入“清除历史数据”后执行永久删除：",
                    "清除历史数据 · 第二次确认", JOptionPane.WARNING_MESSAGE);
            if (!"清除历史数据".equals(phrase)) return;
            new SwingWorker<Integer, Void>() {
                @Override
                protected Integer doInBackground() throws Exception {
                    int count = store.clearHistory();
                    io.github.xunlian.storage.ManualReviewStore.defaultStore().forgetHistoryRules();
                    return count;
                }
                @Override
                protected void done() {
                    try {
                        int count = get();
                        for (JDialog dialog : detailWindows) dialog.dispose();
                        detailWindows.clear();
                        comparisonBaseline = null; comparisonScopes.clear(); updateBaseline();
                        offset = 0;
                        entries = List.of();
                        model.setRowCount(0);
                        status.setText("已清除 " + count + " 次扫描历史及全部数据库链接明细。");
                        JOptionPane.showMessageDialog(HistoryPanel.this, status.getText());
                    } catch (Exception ex) {
                        JOptionPane.showMessageDialog(HistoryPanel.this,
                                "清除失败：" + reason(ex), "清除历史数据", JOptionPane.ERROR_MESSAGE);
                    } finally {
                        clearing = false;
                        endClear.run();
                        refresh();
                    }
                }
            }.execute();
            submitted = true;
        } finally {
            if (!submitted) {
                clearing = false;
                endClear.run();
                refresh();
            }
        }
    }

    private void setActions(boolean enabled) {
        for (var b : new JButton[] {refresh, previous, next}) b.setEnabled(enabled);
    }

    private void openSelected() {
        int row = table.getSelectedRow();
        if (row < 0 || loading) return;
        openEntry(entries.get(table.convertRowIndexToModel(row)));
    }

    private void openEntry(ScanHistoryStore.Entry entry) {
        if (openingResult || loading || clearing) return;
        openingResult = true;
        table.repaint();
        new SwingWorker<ScanHistoryStore.Snapshot, Void>() {
            @Override
            protected ScanHistoryStore.Snapshot doInBackground() throws Exception {
                return store.load(entry.id());
            }

            @Override
            protected void done() {
                try {
                    showSnapshot(entry, get());
                } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("HistoryPanel 操作异常", ex);
                    JOptionPane.showMessageDialog(HistoryPanel.this, "读取失败：" + reason(ex));
                } finally {
                    openingResult = false;
                    table.repaint();
                }
            }
        }.execute();
    }

    private static String statusDescription(String state) {
        return switch (state) {
            case "检测中" -> "检测中：任务尚未结束，最终结果还未保存。";
            case "已完成" -> "已完成：扫描流程已结束；是否发现失效链接或警告，请查看相应计数和详情。";
            case "部分完成" -> "部分完成：已保存现有结果，但存在未完成环节，例如动态页面扫描失败或超时、尚有待处理链接。";
            case "已停止" -> "已停止：用户停止了检测，已保存停止时的结果，未完成全站扫描。";
            case "已暂停" -> "已暂停：已保存断点；当前程序可继续，退出后可在历史中恢复。未完成浏览器页面从该页重新执行。";
            case "异常中断（可恢复）" -> "异常中断（可恢复）：存在自动保存的断点，可选择记录后点击恢复扫描。最后一次断点之后的工作可能需要重做。";
            case "异常中断（无完整结果）" -> "异常中断（无完整结果）：上次程序退出前检测未正常结束，未保存完整结果，需要重新检测。";
            default -> state;
        };
    }

    private static String allStatusDescriptions() {
        return "<html><div style='width:420px'>"
                + statusDescription("检测中") + "<br><br>"
                + statusDescription("已完成") + "<br><br>"
                + statusDescription("部分完成") + "<br><br>"
                + statusDescription("已停止") + "<br><br>"
                + statusDescription("已暂停") + "<br><br>"
                + statusDescription("异常中断（可恢复）") + "<br><br>"
                + statusDescription("异常中断（无完整结果）") + "</div></html>";
    }

    private void configureHistoryTable() {
        table.setTableHeader(new JTableHeader(table.getColumnModel()) {
            @Override
            protected void paintComponent(Graphics graphics) {
                super.paintComponent(graphics);
                int viewColumn = table.convertColumnIndexToView(3);
                Rectangle cell = getHeaderRect(viewColumn);
                FontMetrics metrics = getFontMetrics(getFont());
                int textWidth = metrics.stringWidth("状态    ");
                int x = cell.x + (cell.width - textWidth) / 2 + metrics.stringWidth("状态") + 4;
                new StatusHelpIcon().paintIcon(this, graphics, x, cell.y + (cell.height - 16) / 2);
            }
            @Override
            public String getToolTipText(MouseEvent event) {
                int column = columnAtPoint(event.getPoint());
                return column >= 0 && table.convertColumnIndexToModel(column) == 3
                        ? allStatusDescriptions() : null;
            }
        });
        // 使用默认表头渲染器，仅预留图标位置，保留主题的边框、字体及排序箭头。
        table.getColumnModel().getColumn(3).setHeaderValue("状态    ");
        installStatusHeaderHint();
        table.getTableHeader().setReorderingAllowed(false);
        int[] widths = {185, 240, 100, 180, 80, 70, 70, 90, 90, 420};
        for (int i = 0; i < widths.length; i++)
            table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        var operations = table.getColumnModel().getColumn(9);
        operations.setMinWidth(420);
        operations.setMaxWidth(480);
        operations.setCellRenderer(new HistoryActionCell());
        operations.setCellEditor(new HistoryActionCell());
        ((TableRowSorter<?>) table.getRowSorter()).setSortable(9, false);
    }

    private void installStatusHeaderHint() {
        JTableHeader header = table.getTableHeader();
        // 独立控制表头提示，避免渲染器组件的提示注册及原生弹层行为影响实际显示。
        ToolTipManager.sharedInstance().unregisterComponent(header);
        Popup[] popup = new Popup[1];
        Point[] location = new Point[1];
        Runnable hide = () -> {
            if (popup[0] != null) popup[0].hide();
            popup[0] = null;
        };
        Timer delay = new Timer(300, e -> {
            if (!header.isShowing() || location[0] == null) return;
            JToolTip tip = header.createToolTip();
            tip.setTipText(allStatusDescriptions());
            Point point = new Point(location[0]);
            SwingUtilities.convertPointToScreen(point, header);
            Rectangle screen = header.getGraphicsConfiguration().getBounds();
            Dimension size = tip.getPreferredSize();
            int x = Math.max(screen.x, Math.min(point.x + 12, screen.x + screen.width - size.width));
            int y = Math.max(screen.y, Math.min(point.y + 20, screen.y + screen.height - size.height));
            popup[0] = PopupFactory.getSharedInstance().getPopup(header, tip, x, y);
            popup[0].show();
        });
        delay.setRepeats(false);
        header.addMouseMotionListener(new MouseMotionAdapter() {
            @Override public void mouseMoved(MouseEvent event) {
                int column = header.columnAtPoint(event.getPoint());
                if (column >= 0 && table.convertColumnIndexToModel(column) == 3) {
                    location[0] = event.getPoint();
                    if (popup[0] == null && !delay.isRunning()) delay.start();
                } else {
                    delay.stop();
                    hide.run();
                }
            }
        });
        header.addMouseListener(new MouseAdapter() {
            @Override public void mouseExited(MouseEvent event) { delay.stop(); hide.run(); }
            @Override public void mousePressed(MouseEvent event) { delay.stop(); hide.run(); }
        });
        header.addHierarchyListener(event -> {
            if (!header.isShowing()) { delay.stop(); hide.run(); }
        });
    }

    /**
     * 绘制状态表头的圆形感叹号提示图标，避免依赖系统字体的特殊字符。
     *
     * @author zanghaibin
     */
    private static final class StatusHelpIcon implements Icon {
        @Override public int getIconWidth() { return 16; }
        @Override public int getIconHeight() { return 16; }
        @Override public void paintIcon(Component component, Graphics graphics, int x, int y) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(new Color(0x718096));
                g.setStroke(new BasicStroke(1.3f));
                g.drawOval(x + 1, y + 1, 13, 13);
                g.fillRoundRect(x + 7, y + 4, 2, 5, 2, 2);
                g.fillOval(x + 7, y + 11, 2, 2);
            } finally {
                g.dispose();
            }
        }
    }

    /**
     * 在历史行内展示查看、对比、恢复及删除操作，复用检测结果的文字按钮样式并定位排序后的记录。
     *
     * @author zanghaibin
     */
    private class HistoryActionCell extends AbstractCellEditor
            implements TableCellRenderer, TableCellEditor {
        private final JPanel panel = UiTheme.rowActionsPanel();
        private final JButton button = new JButton("查看结果");
        private final JButton deleteButton = new JButton("删除");
        private ScanHistoryStore.Entry entry;

        HistoryActionCell() {
            UiTheme.textButton(button);
            button.addActionListener(
                    event -> {
                        ScanHistoryStore.Entry target = entry;
                        fireEditingStopped();
                        if (target != null) openEntry(target);
                    });
            panel.add(button);
            for (JButton delegate : new JButton[] {setBaseline, compare, resumeButton}) {
                JButton action = new JButton(delegate == resumeButton ? "恢复扫描" : delegate == compare ? "与基准对比" : "设为基准");
                UiTheme.textButton(action);
                action.addActionListener(e -> {
                    ScanHistoryStore.Entry target = entry;
                    fireEditingStopped();
                    if (target == null || loading || clearing || openingResult) return;
                    int modelRow = entries.indexOf(target);
                    if (modelRow < 0) return;
                    int viewRow = table.convertRowIndexToView(modelRow);
                    if (viewRow < 0) return;
                    table.setRowSelectionInterval(viewRow, viewRow);
                    delegate.doClick();
                });
                panel.add(action);
            }
            UiTheme.textButton(deleteButton);
            deleteButton.addActionListener(event -> {
                ScanHistoryStore.Entry target = entry;
                fireEditingStopped();
                if (target != null && !loading && !clearing && !openingResult && !applicationBusy)
                    deleteEntry(target);
            });
            panel.add(deleteButton);
        }

        private Component prepare(JTable source, boolean selected, int row) {
            int index = source.convertRowIndexToModel(row);
            entry = index >= 0 && index < entries.size() ? entries.get(index) : null;
            button.setEnabled(entry != null && !loading && !openingResult && !clearing);
            for (int i = 1; i <= 3; i++) {
                JButton action = (JButton) panel.getComponent(i);
                String blocked = i == 2 ? comparisonReason(comparisonBaseline, entry,
                        comparisonBaseline == null ? null : comparisonScopes.get(comparisonBaseline.id()),
                        entry == null ? null : comparisonScopes.get(entry.id())) : null;
                action.setToolTipText(blocked);
                if (i == 1) action.setText(isBaseline(entry) ? "对比基准" : "设为基准");
                action.setEnabled(button.isEnabled() && (i != 1 || !isBaseline(entry)) && (i != 2 || blocked == null)
                        && (i != 3 || resumeScan != null && !applicationBusy &&
                        ("已暂停".equals(entry.state()) || "异常中断（可恢复）".equals(entry.state()))));
                if (i == 3) action.setVisible(resumeScan != null);
            }
            boolean activeRun = entry != null && ("检测中".equals(entry.state()) || "已暂停".equals(entry.state()));
            deleteButton.setEnabled(button.isEnabled() && !applicationBusy && !activeRun);
            deleteButton.setToolTipText(applicationBusy
                    ? "检测或保存期间不可删除历史记录"
                    : activeRun ? "正在检测或已暂停的记录不可删除" : "永久删除此条扫描历史、链接明细及断点");
            panel.setBackground(
                    selected
                            ? source.getSelectionBackground()
                            : isBaseline(entry) ? new Color(0xEAF2FF) : row % 2 == 0 ? Color.WHITE : new Color(0xF8FAFD));
            return panel;
        }

        @Override
        public Object getCellEditorValue() {
            return "查看结果";
        }

        @Override
        public Component getTableCellRendererComponent(
                JTable source, Object value, boolean selected, boolean focus, int row, int column) {
            return prepare(source, selected, row);
        }

        @Override
        public Component getTableCellEditorComponent(
                JTable source, Object value, boolean selected, int row, int column) {
            return prepare(source, selected, row);
        }
    }

    private boolean isBaseline(ScanHistoryStore.Entry entry) {
        return comparisonBaseline != null && entry != null && comparisonBaseline.id().equals(entry.id());
    }

    private void updateBaseline() {
        if (comparisonBaseline == null) {
            comparisonLabel.setText("尚未设置对比基准");
            comparisonLabel.setToolTipText(null);
        } else {
            String time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"))
                    .format(Instant.ofEpochMilli(comparisonBaseline.started()));
            comparisonLabel.setText("基准：" + comparisonBaseline.name() + " · " + time);
            comparisonLabel.setToolTipText(io.github.xunlian.report.ComparisonExporter.title(comparisonBaseline));
        }
        clearBaseline.setVisible(comparisonBaseline != null);
        table.repaint();
    }

    static String comparisonReason(ScanHistoryStore.Entry baseline, ScanHistoryStore.Entry current,
            ScanHistoryStore.ComparisonScope left, ScanHistoryStore.ComparisonScope right) {
        if (baseline == null) return "请先设置对比基准";
        if (current == null) return "历史记录不存在";
        if (baseline.id().equals(current.id())) return "不能与基准自身对比";
        if ("检测中".equals(baseline.state()) || "检测中".equals(current.state())) return "检测中的记录暂不可对比";
        if (!java.util.Objects.equals(baseline.kind(), current.kind())) return "仅支持同一检测类型之间对比";
        if (left == null || right == null) return "缺少网站范围信息，无法确认对比范围";
        if ("定时检测".equals(baseline.kind())) {
            if (left.taskId() == null || right.taskId() == null) return "旧记录缺少任务标识，无法确认同一任务";
            return left.taskId().equals(right.taskId()) ? null : "仅支持同一定时任务的执行记录对比";
        }
        if (left.urls().isEmpty() || right.urls().isEmpty()) return "缺少网站入口信息，无法确认对比范围";
        return left.urls().equals(right.urls()) ? null : "仅支持相同网站或相同网站集合之间对比";
    }

    private void compareSelected() {
        if (loading || openingResult || clearing) return;
        int row = table.getSelectedRow();
        if (comparisonBaseline == null || row < 0) { JOptionPane.showMessageDialog(this, "先设置基准，再选择另一条历史进行对比（支持跨页）。"); return; }
        var baseline = comparisonBaseline;
        var current = entries.get(table.convertRowIndexToModel(row));
        String blocked = comparisonReason(baseline, current, comparisonScopes.get(baseline.id()), comparisonScopes.get(current.id()));
        if (blocked != null) { JOptionPane.showMessageDialog(this, blocked); return; }
        if ("检测中".equals(baseline.state()) || "检测中".equals(current.state())) {
            JOptionPane.showMessageDialog(this, "所选记录仍在检测中，请结束或暂停后再比较。"); return;
        }
        openingResult = true; setApplicationBusy(applicationBusy);
        new SwingWorker<io.github.xunlian.model.ScanComparison.Result, Void>() {
            @Override protected io.github.xunlian.model.ScanComparison.Result doInBackground() throws Exception {
                var latestBaseline = store.entry(baseline.id()); var latestCurrent = store.entry(current.id());
                if ("检测中".equals(latestBaseline.state()) || "检测中".equals(latestCurrent.state()))
                    throw new java.io.IOException("所选历史已恢复检测，请结束或暂停后再比较");
                var scopes = store.comparisonScopes(List.of(latestBaseline, latestCurrent));
                String blocked = comparisonReason(latestBaseline, latestCurrent, scopes.get(baseline.id()), scopes.get(current.id()));
                if (blocked != null) throw new java.io.IOException(blocked);
                return io.github.xunlian.model.ScanComparison.compare(latestBaseline, store.load(baseline.id()), latestCurrent, store.load(current.id()));
            }
            @Override protected void done() {
                try {
                    var result = get();
                    JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(HistoryPanel.this), "历史扫描对比", Dialog.ModalityType.MODELESS);
                    dialog.getRootPane().putClientProperty("history.runIds", java.util.Set.of(baseline.id(), current.id()));
                    dialog.setContentPane(new ComparisonPanel(result)); dialog.setSize(1240, 800); dialog.setLocationRelativeTo(HistoryPanel.this);
                    detailWindows.removeIf(window -> !window.isDisplayable()); detailWindows.add(dialog); dialog.setVisible(true);
                } catch (Exception ex) {
                    io.github.xunlian.util.AppLog.error("历史扫描对比失败", ex);
                    JOptionPane.showMessageDialog(HistoryPanel.this, "对比失败：" + reason(ex));
                } finally { openingResult = false; setApplicationBusy(applicationBusy); }
            }
        }.execute();
    }

    private void showSnapshot(ScanHistoryStore.Entry entry, ScanHistoryStore.Snapshot snapshot) {
        JDialog dialog =
                new JDialog(
                        SwingUtilities.getWindowAncestor(this),
                        "历史检测 · " + entry.name(),
                        Dialog.ModalityType.MODELESS);
        dialog.getRootPane().putClientProperty("history.runIds", java.util.Set.of(entry.id()));
        detailWindows.removeIf(window -> !window.isDisplayable());
        detailWindows.add(dialog);
        dialog.setContentPane(buildSnapshotView(entry, snapshot));
        dialog.setSize(1120, 760);
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    JPanel buildSnapshotView(ScanHistoryStore.Entry entry, ScanHistoryStore.Snapshot snapshot) {
        return buildSnapshotView(entry, snapshot, null);
    }

    JPanel buildSnapshotView(ScanHistoryStore.Entry entry, ScanHistoryStore.Snapshot snapshot,
            java.util.function.Consumer<String> detailViewer) {
        JPanel root = new JPanel(new BorderLayout());
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        JPanel selectors = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        JTextField search = new JTextField(22);
        JComboBox<String> site = new JComboBox<>();
        site.addItem("全部站点");
        snapshot.records().stream().map(r -> r.site).distinct().sorted().forEach(site::addItem);
        JComboBox<String> level =
                new JComboBox<>(new String[] {"全部结果", "失效", "警告", "正常", "待检查", "已排除"});
        JButton html = new JButton("导出汇总报告"), csv = new JButton("导出链接CSV");
        selectors.add(new JLabel("站点"));
        selectors.add(site);
        selectors.add(new JLabel("结果"));
        selectors.add(level);
        site.setPreferredSize(new Dimension(150, 34));
        search.putClientProperty("JTextField.placeholderText", "搜索网址、原因或状态码");
        controls.add(csv);
        if (recheck != null) {
            JButton retry = new JButton("重扫异常…");
            retry.addActionListener(e -> recheck.accept(entry, snapshot));
            controls.add(retry);
        }
        DefaultTableModel links = readOnlyModel("所属站点", "类型", "级别", "状态码", "检测链接", "状态结果", "人工处理", "操作");
        JTable results = new JTable(links);
        UiTheme.configureResultTable(results, row -> UiTheme.openResultPage(root, snapshot.records().get(row).url));
        results.setAutoCreateRowSorter(true);
        for (var r : snapshot.records())
            links.addRow(
                    new Object[] {r.site, r.typeText(), r.linkLevel().label, r.status, r.url, r.resultReason(), r.manualSummary(), "查看详情"});
        @SuppressWarnings("unchecked")
        TableRowSorter<DefaultTableModel> sorter =
                (TableRowSorter<DefaultTableModel>) results.getRowSorter();
        Runnable filter =
                () ->
                        sorter.setRowFilter(
                                new RowFilter<DefaultTableModel, Integer>() {
                                    @Override
                                    public boolean include(
                                            Entry<? extends DefaultTableModel, ? extends Integer>
                                                    row) {
                                        LinkRecord record =
                                                snapshot.records().get(row.getIdentifier());
                                        String query =
                                                search.getText()
                                                        .trim()
                                                        .toLowerCase(java.util.Locale.ROOT);
                                        return (site.getSelectedIndex() == 0
                                                        || record.site.equals(
                                                                site.getSelectedItem()))
                                                && (level.getSelectedIndex() == 0
                                                        || record.linkLevel().label.equals(
                                                                level.getSelectedItem()))
                                                && (query.isEmpty()
                                                        || (record.url
                                                                        + " "
                                                                        + record.site
                                                                        + " "
                                                                        + record.resultReason())
                                                                .toLowerCase(java.util.Locale.ROOT)
                                                                .contains(query));
                                    }
                                });
        search.getDocument()
                .addDocumentListener(
                        new DocumentListener() {
                            public void insertUpdate(DocumentEvent e) {
                                filter.run();
                            }

                            public void removeUpdate(DocumentEvent e) {
                                filter.run();
                            }

                            public void changedUpdate(DocumentEvent e) {
                                filter.run();
                            }
                        });
        site.addActionListener(e -> filter.run());
        level.addActionListener(e -> filter.run());
        int[] widths = {140, 65, 75, 80, 420, 280, 170};
        for (int i = 0; i < widths.length; i++)
            results.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        java.util.function.Consumer<LinkRecord> reviewAction = selectedRecord -> {
            if (applicationBusy) { JOptionPane.showMessageDialog(root, "请在当前扫描和保存结束后进行人工处理。"); return; }
            ManualReviewDialog.show(root, selectedRecord, entry.id(), () -> {
                for (int index = 0; index < snapshot.records().size(); index++) {
                    LinkRecord record = snapshot.records().get(index);
                    io.github.xunlian.storage.ManualReviewStore.defaultStore().apply(record, entry.id());
                    links.setValueAt(record.manualSummary(), index, 6);
                }
                results.clearSelection();
            });
        };
        new ResultContextMenu(results, row -> snapshot.records().get(row), () -> !applicationBusy, reviewAction);
        StringBuilder summary =
                new StringBuilder("执行标识：")
                        .append(entry.id())
                        .append("\n状态：")
                        .append(entry.state())
                        .append("；已检查 ")
                        .append(entry.checked())
                        .append("；失效 ")
                        .append(entry.broken())
                        .append("；警告 ")
                        .append(entry.warn())
                        .append("；敏感信息 ")
                        .append(entry.sensitiveCount())
                        .append(" 条；错敏词 ")
                        .append(entry.textCount())
                        .append(" 条")
                        .append("\n");
        for (var s : snapshot.summaries()) {
            summary.append(s.startUrl)
                    .append("；发现 ")
                    .append(s.discovered)
                    .append("；待检查 ")
                    .append(s.pending)
                    .append("；已排除 ")
                    .append(s.excluded)
                    .append("\n");
            if (s.config != null)
                summary.append("检测配置：深度 ")
                        .append(s.config.maxDepth)
                        .append("；页面上限 ")
                        .append(s.config.maxPages)
                        .append("；渲染 ")
                        .append(s.config.renderMode)
                        .append("；检查站外 ")
                        .append(s.config.checkExternal)
                        .append("\n");
        }
        if (snapshot.records().isEmpty()) summary.append("本次没有已保存的链接结果，可能在保存前异常退出。\n");
        summary.append("选择链接查看引用来源及复核证据。\n");
        ResultDetailsPane detailsPane = new ResultDetailsPane(results, 7, row -> snapshot.records().get(row), row -> {
                            var r = snapshot.records().get(row);
                            StringBuilder text =
                                    new StringBuilder(summary)
                                            .append("\n所属站点：")
                                            .append(r.site)
                                            .append("\n检测链接：")
                                            .append(r.url)
                                            .append("\n状态结果：")
                                            .append(r.status > 0 ? "HTTP " + r.status + "；" : "")
                                            .append(r.resultReason())
                                            .append("\n被 ")
                                            .append(r.sources.size())
                                            .append(" 个页面引用（记录引用次数 ")
                                            .append(r.refCount.get())
                                            .append("）：\n  ")
                                            .append(
                                                    String.join(
                                                            "\n  ",
                                                            r.sources.stream().sorted().map(r::sourceDisplay).toList()))
                                            .append("\n");
                            appendDetail(text, "请求方式", r.requestMethod);
                            appendDetail(text, "请求类型", r.requestType);
                            appendDetail(text, "最终地址", r.finalUrl);
                            appendDetail(text, "浏览器复核", r.browserResult);
                            if (r.browserStatus > 0)
                                appendDetail(text, "浏览器状态码", String.valueOf(r.browserStatus));
                            appendDetail(text, "浏览器最终地址", r.browserFinalUrl);
                            appendDetail(text, "浏览器标题", r.browserTitle);
                            appendDetail(text, "浏览器响应摘要", r.browserResponseSnippet);
                            appendDetail(text, "整改复查", r.recheckDetails());
                            appendDetail(text, "访问检测", r.accessSummary());
                            appendDetail(text, "动态扫描", r.dynamicSummary());
                            if (!r.urlAliases.isEmpty()) appendDetail(text, "规则合并地址", r.urlAliases.toString());
                            appendDetail(text, "人工处理", r.manualDetails());
                            appendDetail(text, "内容检测", r.contentDetails());
                            appendDetail(text, "响应摘要", r.responseSnippet);
                            appendDetail(text, "原始 HTTP 访问限制", r.accessRestriction);
                            appendDetail(text, "排除原因", r.excludedReason);
                            if (detailViewer != null) detailViewer.accept(text.toString());
                            return text.toString();
        });
        detailsPane.configureReview(row -> !applicationBusy
                        && snapshot.records().get(row).level != LinkRecord.Level.PENDING
                        && snapshot.records().get(row).level != LinkRecord.Level.SKIPPED,
                row -> reviewAction.accept(snapshot.records().get(row)));
        root.add(UiTheme.resultPanel("链接检测", selectors, search, controls, null, results), BorderLayout.CENTER);
        html.addActionListener(e -> export(root, entry.id(), snapshot, true, html, csv));
        csv.addActionListener(e -> export(root, entry.id(), snapshot, false, html, csv));
        JPanel view = new JPanel(new BorderLayout());
        DetectionResultsPanel categorized = new DetectionResultsPanel(root);
        categorized.configureReportSummaries(snapshot::summaries);
        categorized.configureReview(() -> !applicationBusy, reviewAction);
        categorized.refresh(snapshot.records());
        view.add(categorized, BorderLayout.CENTER);
        JPanel commonActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        commonActions.add(html);
        view.add(commonActions, BorderLayout.SOUTH);
        return view;
    }

    private void export(
            Component parent,
            String runId,
            ScanHistoryStore.Snapshot snapshot,
            boolean html,
            JButton... buttons) {
        java.io.File file = (html ? ReportFiles.LINKS_HTML : ReportFiles.LINKS_CSV).choose(parent, snapshot.summaries());
        if (file == null) return;
        for (var b : buttons) b.setEnabled(false);
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws Exception {
                store.applyReviews(runId, snapshot.records());
                if (html)
                    ReportExporter.exportHtml(
                            file,
                            snapshot.records().stream()
                                    .filter(
                                            r ->
                                                    r.level == LinkRecord.Level.BROKEN
                                                            || r.level == LinkRecord.Level.WARN)
                                    .toList(),
                            snapshot.summaries(),
                            snapshot.records());
                else ReportExporter.exportCsv(file, snapshot.records());
                return null;
            }

            @Override
            protected void done() {
                try {
                    get();
                    JOptionPane.showMessageDialog(parent, "已导出：" + file.getAbsolutePath());
                } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("HistoryPanel 操作异常", ex);
                    JOptionPane.showMessageDialog(parent, "导出失败：" + reason(ex));
                } finally {
                    for (var b : buttons) b.setEnabled(true);
                }
            }
        }.execute();
    }

    private static void appendDetail(StringBuilder text, String label, String value) {
        if (value != null && !value.isBlank())
            text.append(label).append("：").append(value).append("\n");
    }

    private static String reason(Exception ex) {
        return (ex.getCause() == null ? ex : ex.getCause()).getMessage();
    }

    private static DefaultTableModel readOnlyModel(String... columns) {
        return new DefaultTableModel(columns, 0) {
            @Override
            public boolean isCellEditable(int row, int col) {
                return "操作".equals(getColumnName(col));
            }

            @Override
            public Class<?> getColumnClass(int column) {
                return getRowCount() > 0 && getValueAt(0, column) != null
                        ? getValueAt(0, column).getClass()
                        : Object.class;
            }
        };
    }
}
