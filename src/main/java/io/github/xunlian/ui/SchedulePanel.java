package io.github.xunlian.ui;

import io.github.xunlian.schedule.ScheduleService;
import io.github.xunlian.schedule.ScheduledTask;
import io.github.xunlian.storage.MailSettingsStore;
import io.github.xunlian.schedule.*;
import io.github.xunlian.storage.ScheduleStore;
import io.github.xunlian.util.UrlUtil;

import java.awt.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.function.*;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;

/**
 * 管理定时检测任务的新增、编辑、暂停与删除，并在检测器空闲时派发到期任务。
 *
 * @author zanghaibin
 */
public class SchedulePanel extends JPanel {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZONE);
    private final ScheduleStore store = ScheduleStore.defaultStore();
    private ScheduleService service;
    private final TaskModel model = new TaskModel();
    private final JTable table = new JTable(model);
    private final JLabel status = new JLabel("定时任务就绪");
    private final JTextArea history = new JTextArea(5, 30);
    private final Supplier<List<String>> pickUrls;
    private final BooleanSupplier busy;
    private final Consumer<ScheduledTask> dispatch;
    private boolean pausedOnError;
    private boolean exitSuspended;

    /** 退出收尾期间停止调度，失败返回窗口后可恢复。 */
    public void setExitSuspended(boolean suspended) {
        exitSuspended = suspended;
    }
    private String activeTaskId;

    public SchedulePanel(
            Supplier<List<String>> pickUrls,
            BooleanSupplier busy,
            Consumer<ScheduledTask> dispatch) {
        super(new BorderLayout(8, 8));
        this.pickUrls = pickUrls;
        this.busy = busy;
        this.dispatch = dispatch;
        setBorder(BorderFactory.createEmptyBorder(16, 20, 16, 20));
        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        addButton(toolbar, "新增定时任务", () -> edit(null));
        addButton(toolbar, "重新加载", this::reload);
        addButton(toolbar, "邮件设置", () -> MailSettingsPanel.show(this));
        JPanel header = new JPanel(new BorderLayout(8, 8));
        header.add(new JLabel("程序保持运行时自动执行（北京时间）；忙时等待，错过的多次执行合并为一次。"), BorderLayout.NORTH);
        header.add(toolbar, BorderLayout.CENTER);
        //header.add(new JLabel("检测参数采用执行时已保存的默认设置；每次结果自动保存到 reports 文件夹。"), BorderLayout.SOUTH);
        add(UiTheme.section("定时任务", "安排自动巡检，让重复检测按计划执行。", header), BorderLayout.NORTH);
        table.setRowHeight(52);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setAutoCreateRowSorter(true);
        configureTaskTable();
        JScrollPane tasksScroll = new JScrollPane(table);
        tasksScroll.setBorder(BorderFactory.createEmptyBorder());
        add(UiTheme.section("任务列表", "在任务行内管理计划、查看最近一次报告与执行日志。", tasksScroll), BorderLayout.CENTER);
        history.setEditable(false);
        JPanel footer = UiTheme.card(new BorderLayout(6, 8));
        status.setForeground(UiTheme.MUTED);
        footer.add(status, BorderLayout.NORTH);
        footer.add(new JScrollPane(history), BorderLayout.CENTER);
        history.setMargin(new Insets(8, 10, 8, 10));
        history.setLineWrap(true);
        history.setWrapStyleWord(true);
        add(footer, BorderLayout.SOUTH);
        reload();
        new javax.swing.Timer(1000, e -> tick()).start();
    }

    private void addButton(JPanel panel, String text, Runnable action) {
        JButton button = new JButton(text);
        if (text.startsWith("新增")) UiTheme.primary(button);
        if (text.equals("删除")) button.setForeground(UiTheme.RED);
        button.addActionListener(e -> action.run());
        panel.add(button);
    }

    private void reload() {
        try {
            service = new ScheduleService(store);
            pausedOnError = false;
            status.setText("定时任务已加载");
        } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("SchedulePanel 操作异常", ex);
            pausedOnError = true;
            status.setText("任务加载失败，请检查本地数据库或重新保存任务后重新加载：" + ex.getMessage());
        }
        model.fireTableDataChanged();
    }

    private void viewReport(ScheduledTask task) {
        try {
            Path report =
                    latestReport(Path.of(System.getProperty("user.dir"), "reports"), task.id());
            if (report == null) {
                JOptionPane.showMessageDialog(this, "此任务暂无可查看的报告。任务执行并保存报告后可在此打开。");
                return;
            }
            if (!Desktop.isDesktopSupported()
                    || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                JOptionPane.showMessageDialog(this, "请使用浏览器打开报告：\n" + report.toAbsolutePath());
                return;
            }
            Desktop.getDesktop().browse(report.toUri());
        } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("SchedulePanel 操作异常", ex);
            JOptionPane.showMessageDialog(this, "打开报告失败：" + ex.getMessage());
        }
    }

    private void viewLog(ScheduledTask task) {
        try {
            Path file =
                    latestFile(
                            Path.of(System.getProperty("user.dir"), "reports"),
                            task.id(),
                            "execution.log");
            if (file == null) {
                JOptionPane.showMessageDialog(this, "此任务暂无执行日志，下次执行时会自动保存。");
                return;
            }
            JTextArea text = new JTextArea(Files.readString(file), 24, 90);
            text.setEditable(false);
            text.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
            text.setCaretPosition(0);
            JPanel content = new JPanel(new BorderLayout(8, 8));
            content.add(new JLabel(file.toString()), BorderLayout.NORTH);
            content.add(new JScrollPane(text), BorderLayout.CENTER);
            JOptionPane.showMessageDialog(
                    this, content, task.name() + " · 最近执行日志", JOptionPane.PLAIN_MESSAGE);
        } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("SchedulePanel 操作异常", ex);
            JOptionPane.showMessageDialog(this, "读取日志失败：" + ex.getMessage());
        }
    }

    private void configureTaskTable() {
        table.getTableHeader().setReorderingAllowed(false);
        int[] widths = {170, 70, 150, 185, 140, 340};
        for (int i = 0; i < widths.length; i++)
            table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        var operations = table.getColumnModel().getColumn(5);
        operations.setMinWidth(340);
        operations.setMaxWidth(340);
        operations.setCellRenderer(new TaskActionCell());
        operations.setCellEditor(new TaskActionCell());
        ((javax.swing.table.TableRowSorter<?>) table.getRowSorter()).setSortable(5, false);
        var centered = new javax.swing.table.DefaultTableCellRenderer();
        centered.setHorizontalAlignment(SwingConstants.CENTER);
        table.getColumnModel().getColumn(1).setCellRenderer(centered);
        table.getColumnModel()
                .getColumn(4)
                .setCellRenderer(
                        (source, value, selected, focus, row, column) -> {
                            JLabel label = new JLabel("  " + value + "  ", SwingConstants.CENTER);
                            String state = String.valueOf(value);
                            Color color =
                                    state.contains("执行中")
                                            ? UiTheme.BLUE
                                            : state.contains("暂停") || state.contains("已触发")
                                                    ? UiTheme.MUTED
                                                    : state.contains("到期，")
                                                            ? UiTheme.AMBER
                                                            : new Color(0x16865D);
                            label.setForeground(color);
                            label.setOpaque(true);
                            label.setBackground(
                                    new Color(
                                            color.getRed(), color.getGreen(), color.getBlue(), 20));
                            JPanel cell = new JPanel(new GridBagLayout());
                            cell.setBackground(
                                    selected
                                            ? source.getSelectionBackground()
                                            : row % 2 == 0 ? Color.WHITE : new Color(0xF8FAFD));
                            cell.add(label);
                            return cell;
                        });
    }

    /** 根据持久化的任务标识查找最近一次归档，避免改名或重启后丢失关联。 */
    static Path latestReport(Path directory, String taskId) throws IOException {
        return latestFile(directory, taskId, "report.html");
    }

    static Path latestFile(Path directory, String taskId, String filename) throws IOException {
        if (!Files.isDirectory(directory)) return null;
        try (var entries = Files.list(directory)) {
            for (Path entry :
                    entries.filter(Files::isDirectory)
                            .sorted(
                                    Comparator.comparing((Path p) -> p.getFileName().toString())
                                            .reversed())
                            .toList()) {
                Path marker = entry.resolve("task-id.txt");
                Path report = entry.resolve(filename);
                if (Files.isRegularFile(marker)
                        && Files.isRegularFile(report)
                        && Files.readString(marker).trim().equals(taskId))
                    return report.toAbsolutePath();
            }
        }
        return null;
    }

    private void tick() {
        if (service == null || pausedOnError || exitSuspended) return;
        try {
            Optional<ScheduledTask> due = service.claimDue(Instant.now(), busy.getAsBoolean());
            if (due.isPresent()) {
                model.fireTableDataChanged();
                ScheduledTask task = due.get();
                activeTaskId = task.id();
                appendHistory("启动定时任务：" + task.name());
                try {
                    dispatch.accept(task);
                } catch (RuntimeException ex) {
                    activeTaskId = null;
                    appendHistory("任务启动失败：" + task.name() + "；" + ex.getMessage());
                }
            }
            if (model.getRowCount() > 0) model.fireTableRowsUpdated(0, model.getRowCount() - 1);
        } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("SchedulePanel 操作异常", ex);
            pausedOnError = true;
            status.setText("调度已暂停，保存任务状态失败，请处理后重新加载：" + ex.getMessage());
        }
    }

    /** 清除当前执行任务，并将完成消息加入调度记录。 */
    public void taskCompleted(String message) {
        activeTaskId = null;
        appendHistory(message);
        model.fireTableDataChanged();
    }

    /** 将带时间戳的消息显示在定时任务运行记录中。 */
    public void appendHistory(String message) {
        String line = FORMAT.format(Instant.now()) + "  " + message;
        status.setText(line);
        history.append(line + "\n");
        if (history.getDocument().getLength() > 50000) history.replaceRange("", 0, 20000);
        history.setCaretPosition(history.getDocument().getLength());
    }

    private void edit(ScheduledTask existing) {
        if (service == null || pausedOnError) {
            JOptionPane.showMessageDialog(this, "请先解决配置错误并重新加载");
            return;
        }
        JTextField name = new JTextField(existing == null ? "网站定时巡检" : existing.name(), 28);
        JCheckBox email =
                new JCheckBox(
                        "邮件提醒：执行完成后发送报告到网站负责人邮箱", existing != null && existing.emailNotification());
        JButton mailSettings = new JButton("邮件设置");
        mailSettings.addActionListener(event -> MailSettingsPanel.show(this));
        DefaultListModel<String> selectedUrls = new DefaultListModel<>();
        if (existing != null) existing.urls().forEach(selectedUrls::addElement);
        javax.swing.table.AbstractTableModel urlModel = new javax.swing.table.AbstractTableModel() {
            @Override public int getRowCount() { return selectedUrls.size(); }
            @Override public int getColumnCount() { return 2; }
            @Override public String getColumnName(int column) { return column == 0 ? "检测网站" : "操作"; }
            @Override public Object getValueAt(int row, int column) { return column == 0 ? selectedUrls.get(row) : ""; }
            @Override public boolean isCellEditable(int row, int column) { return column == 1; }
        };
        JTable urls = new JTable(urlModel);
        urls.getColumnModel().getColumn(0).setPreferredWidth(540);
        TableRowActions.install(urls, 1, selectedUrls::get,
                new TableRowActions.Action("移除", selectedUrls::remove));
        selectedUrls.addListDataListener(new javax.swing.event.ListDataListener() {
            public void intervalAdded(javax.swing.event.ListDataEvent event) { urlModel.fireTableDataChanged(); }
            public void intervalRemoved(javax.swing.event.ListDataEvent event) { urlModel.fireTableDataChanged(); }
            public void contentsChanged(javax.swing.event.ListDataEvent event) { urlModel.fireTableDataChanged(); }
        });
        urls.setPreferredScrollableViewportSize(new Dimension(640, 204));
        urls.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        urls.setToolTipText("仅支持从网址库选择；可选中列表项后移除");
        CronEditorPanel cronEditor;
        try {
            cronEditor = new CronEditorPanel(existing);
        } catch (RuntimeException ex) {
            JOptionPane.showMessageDialog(this, "此 Cron 不属于简易表单支持的规则，请使用常用规则重新配置。");
            return;
        }
        JPanel form = new JPanel(new BorderLayout(8, 8));
        JPanel nameRow = new JPanel(new BorderLayout(8, 0));
        nameRow.add(new JLabel("任务名称"), BorderLayout.WEST);
        nameRow.add(name, BorderLayout.CENTER);
        JPanel top = new JPanel(new BorderLayout(0, 8));
        top.add(nameRow, BorderLayout.NORTH);
        JPanel mailOptions = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        mailOptions.add(email);
        mailOptions.add(mailSettings);
        top.add(mailOptions, BorderLayout.SOUTH);
        form.add(top, BorderLayout.NORTH);
        form.add(cronEditor, BorderLayout.CENTER);
        if (existing != null
                && existing.cronExpression().isEmpty()
                && existing.intervalMinutes() > 0) {
            form.add(new JLabel("旧版间隔任务：保存后按当前表单的 Cron 规则执行。"), BorderLayout.SOUTH);
        }
        JPanel editor = new JPanel(new BorderLayout(8, 8));
        editor.add(form, BorderLayout.NORTH);
        editor.add(new JScrollPane(urls), BorderLayout.CENTER);
        JPanel urlActions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        urlActions.add(new JLabel("检测网站（仅限从网址库选择）"));
        addButton(
                urlActions,
                "从网址库选择…",
                () -> {
                    List<String> picked = pickUrls.get();
                    if (picked != null) {
                        for (String url : picked)
                            if (!selectedUrls.contains(url)) selectedUrls.addElement(url);
                    }
                });
        JButton remove = new JButton("移除选中");
        remove.setEnabled(false);
        urls.getSelectionModel().addListSelectionListener(event -> remove.setEnabled(urls.getSelectedRowCount() > 0));
        remove.addActionListener(
                event -> {
                    int[] indices = urls.getSelectedRows();
                    for (int i = indices.length - 1; i >= 0; i--) selectedUrls.remove(indices[i]);
                });
        urlActions.add(remove);
        editor.add(urlActions, BorderLayout.SOUTH);
        while (JOptionPane.showConfirmDialog(
                        this,
                        editor,
                        existing == null ? "新增定时任务" : "编辑定时任务",
                        JOptionPane.OK_CANCEL_OPTION,
                        JOptionPane.PLAIN_MESSAGE)
                == JOptionPane.OK_OPTION) {
            try {
                Instant execution = cronEditor.executionTime();
                if (selectedUrls.isEmpty()) throw new IllegalArgumentException("请先从网址库选择至少一个网站");
                LinkedHashSet<String> normalized = new LinkedHashSet<>();
                for (String line : Collections.list(selectedUrls.elements())) {
                    line = line.trim();
                    if (line.isEmpty()) continue;
                    String url = UrlUtil.normalizeInput(line);
                    if (url == null) throw new IllegalArgumentException("网址无效：" + line);
                    normalized.add(url);
                }
                ScheduledTask task =
                        new ScheduledTask(
                                existing == null ? UUID.randomUUID().toString() : existing.id(),
                                name.getText().trim(),
                                List.copyOf(normalized),
                                execution,
                                0,
                                existing == null || existing.enabled(),
                                cronEditor.expression(),
                                email.isSelected());
                if (email.isSelected())
                    MailSettingsStore.defaultStore()
                            .load()
                            .validate();
                service.put(task);
                model.fireTableDataChanged();
                return;
            } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("SchedulePanel 操作异常", ex);
                JOptionPane.showMessageDialog(this, "保存任务失败：" + ex.getMessage());
            }
        }
    }

    /**
     * 表示需要持久化并可能发生 I/O 错误的定时任务操作。
     *
     * @author zanghaibin
     */
    @FunctionalInterface
    private interface StorageAction {
        void run() throws Exception;
    }

    private void mutate(StorageAction action) {
        try {
            action.run();
            model.fireTableDataChanged();
        } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("SchedulePanel 操作异常", ex);
            JOptionPane.showMessageDialog(this, "保存任务失败：" + ex.getMessage());
        }
    }

    /**
     * 显示任务频次、下次执行时间及等待检测空闲的状态。
     *
     * @author zanghaibin
     */
    private class TaskModel extends AbstractTableModel {
        private final String[] columns = {"任务名称", "网站数", "执行频次 / Cron", "下次执行（北京时间）", "状态", "操作"};

        @Override
        public int getRowCount() {
            return service == null ? 0 : service.tasks().size();
        }

        @Override
        public int getColumnCount() {
            return columns.length;
        }

        @Override
        public String getColumnName(int column) {
            return columns[column];
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return column >= 5;
        }

        @Override
        public Object getValueAt(int row, int column) {
            ScheduledTask task = service.tasks().get(row);
            return switch (column) {
                case 0 -> task.name();
                case 1 -> task.urls().size();
                case 2 ->
                        !task.cronExpression().isEmpty()
                                ? task.cronExpression()
                                : task.intervalMinutes() == 0
                                        ? "仅一次"
                                        : "旧版每 " + task.intervalMinutes() + " 分钟";
                case 3 -> task.enabled() ? FORMAT.format(task.nextRun()) : "—";
                case 4 ->
                        task.id().equals(activeTaskId)
                                ? "正在执行"
                                : !task.enabled()
                                        ? "已暂停 / 单次已触发"
                                        : task.nextRun().isAfter(Instant.now())
                                                ? "等待到期"
                                                : "已到期，等待执行";
                default -> "操作";
            };
        }
    }

    /**
     * 在任务行内显示操作按钮，并将排序后的行映射回对应任务。
     *
     * @author zanghaibin
     */
    private class TaskActionCell extends AbstractCellEditor
            implements javax.swing.table.TableCellRenderer, javax.swing.table.TableCellEditor {
        private final JPanel panel = UiTheme.rowActionsPanel();
        private final JButton toggle;
        private ScheduledTask task;

        TaskActionCell() {
            actionButton("编辑", SchedulePanel.this::edit);
            toggle =
                    actionButton(
                            "暂停",
                            target ->
                                    mutate(
                                            () ->
                                                    service.put(
                                                            target.withEnabled(
                                                                    !target.enabled()))));
            toggle.setToolTipText("启用或暂停后续调度，不中断正在执行的检测");
            actionButton(
                            "删除",
                            target -> {
                                if (JOptionPane.showConfirmDialog(
                                                SchedulePanel.this,
                                                "删除任务“" + target.name() + "”？",
                                                "删除任务",
                                                JOptionPane.YES_NO_OPTION)
                                        == JOptionPane.YES_OPTION)
                                    mutate(() -> service.delete(target.id()));
                            })
                    .setForeground(UiTheme.RED);
            actionButton("查看报告", SchedulePanel.this::viewReport);
            actionButton("查看日志", SchedulePanel.this::viewLog);
        }

        private JButton actionButton(String title, Consumer<ScheduledTask> action) {
            JButton button = new JButton(title);
            UiTheme.textButton(button);
            button.addActionListener(
                    event -> {
                        ScheduledTask target = task;
                        fireEditingStopped();
                        if (target != null) action.accept(target);
                    });
            panel.add(button);
            return button;
        }

        private Component prepare(JTable source, boolean selected, int row) {
            task = service.tasks().get(source.convertRowIndexToModel(row));
            toggle.setText(task.enabled() ? "暂停" : "启用");
            panel.setBackground(
                    selected
                            ? source.getSelectionBackground()
                            : row % 2 == 0 ? Color.WHITE : new Color(0xF8FAFD));
            return panel;
        }

        @Override
        public Object getCellEditorValue() {
            return "操作";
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
}
