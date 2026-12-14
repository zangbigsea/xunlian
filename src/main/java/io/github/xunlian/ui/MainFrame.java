package io.github.xunlian.ui;

import io.github.xunlian.schedule.ReportMailNotifier;
import io.github.xunlian.schedule.ScheduledRunLog;
import io.github.xunlian.storage.MailSettingsStore;
import io.github.xunlian.storage.ScanHistoryStore;
import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.crawler.RecheckPlan;
import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.report.ReportExporter;
import io.github.xunlian.schedule.ScheduledTask;
import io.github.xunlian.storage.CrawlSettingsStore;
import io.github.xunlian.util.UrlUtil;

import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.Collectors;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableRowSorter;

/**
 * 管理单站和多站检测流程，展示检查结果并提供报告导出入口。
 *
 * @author zanghaibin
 */
public class MainFrame extends JFrame {

    private final JTextArea urlsArea = new JTextArea("", 1, 45);
    private final JButton btnAddUrls = new JButton("添加网址");
    private final JPanel sourceActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
    private final JPanel executionActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));

    private final JTabbedPane mainTabs = new JTabbedPane();
    private SiteManagerPanel siteManagerPanel;
    private SchedulePanel schedulePanel;
    private ScheduledTask activeScheduledTask;
    private volatile ScheduledRunLog scheduledRunLog;
    private boolean resultsArchived;
    private final ScanHistoryStore historyStore =
            ScanHistoryStore.defaultStore();
    private HistoryPanel historyPanel;
    private String historyRunId;
    private boolean historySaved = true;
    private boolean savingHistory;
    private boolean batchTransition;
    private boolean clearingHistory;
    private boolean batchFinalized;
    private boolean batchPaused;
    private boolean checkpointSaving;
    private boolean closingWithCheckpoint;
    private boolean exitInProgress;
    private volatile boolean exitCheckpointSaved;
    private final io.github.xunlian.storage.ScanCheckpointStore checkpointStore =
            io.github.xunlian.storage.ScanCheckpointStore.defaultStore();
    private final List<Crawler.Checkpoint> batchSites = new ArrayList<>();
    private final List<Crawler> batchCrawlers = new ArrayList<>();
    private final JButton btnPause = new JButton("暂停");

    private final CrawlSettingsPanel settingsPanel = new CrawlSettingsPanel();
    private final SqlQueryPanel sqlQueryPanel = new SqlQueryPanel();

    private RecheckPlan activeRecheck;
    private final JButton btnRecheck = new JButton("重扫异常…");
    private final JButton btnStart = new JButton("开始检查");
    private final JButton btnSkipSite = new JButton("跳过当前站");
    private final JButton btnStop = new JButton("停止全部");
    private final JButton btnReport = new JButton("生成汇总HTML报告");
    private final JButton btnSplitReport = new JButton("按站点分别导出HTML");
    private final JButton btnCsv = new JButton("导出链接CSV");

    private final JComboBox<String> siteFilterBox = new JComboBox<>(new String[] {"全部站点"});
    private final JButton statusFilterButton = new JButton("状态码：全部");
    private final Set<Integer> selectedStatuses = new LinkedHashSet<>();
    private final Set<Integer> availableStatuses = new java.util.TreeSet<>();
    private final JPopupMenu statusMenu = new JPopupMenu();
    private final JTextField searchField = new JTextField(22);
    private final JCheckBox chkShowWarn = new JCheckBox("显示警告", true);
    private final JCheckBox chkShowOk = new JCheckBox("显示正常链接(200)", false);
    private final JCheckBox chkShowExternal = new JCheckBox("显示站外", true);

    private final IssueTableModel model = new IssueTableModel();
    private final JTable table = new JTable(model);
    private final TableRowSorter<IssueTableModel> sorter = new TableRowSorter<>(model);
    private final JTextArea sourcesArea = new JTextArea();
    private final JTextArea logArea = new JTextArea();
    private JFrame logFrame;
    private final JLabel statusLabel = new JLabel("准备就绪，输入网站后开始检测。");
    private DetectionResultsPanel detectionResults;
    private final JProgressBar progress = new JProgressBar();
    private final JLabel scanIndicator = new JLabel("就绪");

    private final ConcurrentLinkedQueue<String> logQueue = new ConcurrentLinkedQueue<>();

    // 批量任务状态
    private final List<String> siteQueue = Collections.synchronizedList(new ArrayList<>());
    private final List<Crawler> finishedCrawlers = Collections.synchronizedList(new ArrayList<>());
    private volatile int currentSiteIndex = -1;
    private volatile CrawlConfig baseConfig;
    private volatile Crawler currentCrawler;
    private volatile boolean running;
    private volatile boolean stoppingAll;

    public MainFrame() {
        super("巡链 · 网站链接巡检工具");
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        addWindowListener(
                new WindowAdapter() {
                    @Override
                    public void windowClosed(WindowEvent e) {
                        if (logFrame != null) logFrame.dispose();
                    }

                    @Override
                    public void windowClosing(WindowEvent e) {
                        if (exitInProgress) return;
                        if (exitCheckpointSaved) {
                            exitSafely(true);
                            return;
                        }
                        if (batchTransition || savingHistory || checkpointSaving || clearingHistory) {
                            JOptionPane.showMessageDialog(MainFrame.this, "正在保存或发送数据，请完成后退出。"); return;
                        }
                        if (running) {
                            Object[] options = {"保存断点并退出", "停止并退出", "取消"};
                            int answer = JOptionPane.showOptionDialog(MainFrame.this,
                                    "检测尚未结束，可保存断点后退出。恢复时未完成的浏览器页面将重新执行。",
                                    "退出", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE,
                                    null, options, options[0]);
                            if (answer == 0) {
                                exitSafely(true); return;
                            }
                            if (answer != 1) return;
                        }
                        exitSafely(false);
                    }
                });

        JPanel checkPanel = new JPanel(new BorderLayout(0, 8));
        checkPanel.setBorder(BorderFactory.createEmptyBorder(16, 20, 16, 20));
        JPanel overview = new JPanel(new BorderLayout(0, 14));
        overview.add(buildConfigPanel(), BorderLayout.NORTH);
        checkPanel.add(overview, BorderLayout.NORTH);
        checkPanel.add(buildCenter(), BorderLayout.CENTER);
        checkPanel.add(buildStatusBar(), BorderLayout.SOUTH);

        siteManagerPanel =
                new SiteManagerPanel(
                        selectedUrls -> {
                            if (running) {
                                JOptionPane.showMessageDialog(this, "当前正在检测中，请先停止后再更换检测列表。");
                                return;
                            }
                            urlsArea.setText(String.join("\n", selectedUrls));
                            mainTabs.setSelectedIndex(0);
                        });

        mainTabs.addTab("手动任务", checkPanel);
        schedulePanel =
                new SchedulePanel(
                        () -> siteManagerPanel.showSelectDialog(this),
                        () ->
                                exitInProgress || running || savingHistory || clearingHistory || checkpointSaving
                                        || java.util.Arrays.stream(Window.getWindows())
                                                .anyMatch(
                                                        window ->
                                                                window.isShowing()
                                                                        && window
                                                                                instanceof
                                                                                Dialog dialog
                                                                        && dialog.isModal()),
                        this::startScheduledCrawl);
        mainTabs.addTab("定时任务", schedulePanel);
        mainTabs.addTab("网址库", siteManagerPanel);
        try {
            historyStore.recoverInterrupted();
            io.github.xunlian.storage.ManualReviewStore.defaultStore().refresh();
        } catch (java.io.IOException ex) {
                io.github.xunlian.util.AppLog.error("MainFrame 操作异常", ex);
            JOptionPane.showMessageDialog(this, "历史数据库加载失败：" + ex.getMessage());
        }
        historyPanel = new HistoryPanel(historyStore,
                (entry, snapshot) -> startRecheck(snapshot, entry.id(), entry.name()), () -> {
            if (exitInProgress || running || savingHistory || clearingHistory || checkpointSaving) {
                JOptionPane.showMessageDialog(this, "检测、历史保存或邮件发送期间不能清除历史，请稍后重试。");
                return false;
            }
            clearingHistory = true;
            btnStart.setEnabled(false);
            return true;
        }, () -> {
            clearingHistory = false;
            setRunning(running);
        });
        historyPanel.onResume(this::resumeHistory);
        mainTabs.addTab("历史记录", historyPanel);
        mainTabs.addTab("检测设置", settingsPanel);
        mainTabs.addTab("数据查询", sqlQueryPanel);
        mainTabs.addChangeListener(
                e -> {
                    if (mainTabs.getSelectedComponent() == historyPanel) historyPanel.refresh();
                    if (mainTabs.getSelectedComponent() == sqlQueryPanel) sqlQueryPanel.refreshTables();
                });
        JPanel root = new JPanel(new BorderLayout());
        root.add(mainTabs, BorderLayout.CENTER);
        setContentPane(root);

        btnStart.addActionListener(e -> startBatchCrawl());
        btnRecheck.addActionListener(e -> startRecheck(
                new ScanHistoryStore.Snapshot(collectSummaries(), collectRecords()),
                historyRunId, "当前检测结果"));
        btnSkipSite.addActionListener(e -> skipCurrentSite());
        btnStop.addActionListener(e -> stopAllCrawl());
        btnPause.addActionListener(e -> togglePause());
        btnReport.addActionListener(e -> exportHtml());
        btnSplitReport.addActionListener(e -> exportPerSiteHtml());
        btnCsv.addActionListener(e -> exportCsv());
        setRunning(false);

        new Timer(500, e -> {
            try {
                refreshUi();
            } catch (RuntimeException ex) {
                io.github.xunlian.util.AppLog.error("刷新扫描界面失败", ex);
            } finally {
                refreshLog();
            }
        }).start();
        new Timer(20000, e -> { if (running && !batchTransition && !batchFinalized && !checkpointSaving && !closingWithCheckpoint && !exitInProgress) saveCheckpoint(); }).start();

        setMinimumSize(new Dimension(1100, 780));
        Rectangle screen =
                GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        setSize(Math.min(1400, screen.width), Math.min(980, screen.height));
        setLocationRelativeTo(null);
    }

    // ------------------------------------------------------------ 界面构建

    private JComponent buildConfigPanel() {
        JPanel panel = UiTheme.card(new BorderLayout());
        panel.setBorder(BorderFactory.createCompoundBorder(
                new com.formdev.flatlaf.ui.FlatLineBorder(new Insets(0, 0, 0, 0),
                        new Color(0xDCE2EC), 1, 16),
                BorderFactory.createEmptyBorder(4, 8, 4, 8)));
        urlsArea.setMargin(new Insets(4, 6, 4, 6));
        urlsArea.setOpaque(false);
        urlsArea.getAccessibleContext().setAccessibleName("待检查网址");
        urlsArea.setLineWrap(false);
        urlsArea.setToolTipText("每行一个网址，支持域名和子目录入口（如 example.test/credit/）；未写协议时自动选择，并去重");
        JScrollPane inputScroll = new JScrollPane(urlsArea);
        inputScroll.setBorder(BorderFactory.createEmptyBorder());
        inputScroll.setOpaque(false);
        inputScroll.getViewport().setOpaque(false);
        inputScroll.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        UiTheme.primary(btnStart);

        JPopupMenu addMenu = new JPopupMenu();
        JMenuItem pickFromRepo = new JMenuItem("从网址库选择…");
        pickFromRepo.addActionListener(e -> pickFromSiteRepo());
        JMenuItem importUrls = new JMenuItem("导入文件…");
        importUrls.addActionListener(e -> importUrlsFromFile());
        addMenu.add(pickFromRepo);
        addMenu.add(importUrls);
        btnAddUrls.setToolTipText("选择网址来源");
        btnAddUrls.addActionListener(e -> addMenu.show(btnAddUrls, 0, btnAddUrls.getHeight()));
        sourceActions.add(btnAddUrls);

        btnStop.setForeground(UiTheme.RED);
        executionActions.add(btnSkipSite);
        executionActions.add(btnPause);
        executionActions.add(btnStop);
        Dimension inputSize = inputScroll.getPreferredSize();
        int buttonHeight = btnStart.getPreferredSize().height;
        UiTheme.textButton(btnAddUrls);
        btnAddUrls.setPreferredSize(new Dimension(btnAddUrls.getPreferredSize().width, buttonHeight));
        sourceActions.add(btnStart);

        JPanel actions = new JPanel(new BorderLayout());
        actions.add(sourceActions, BorderLayout.EAST);
        actions.add(executionActions, BorderLayout.CENTER);
        executionActions.setVisible(false);
        inputScroll.setPreferredSize(new Dimension(inputSize.width, buttonHeight + 16));
        panel.add(inputScroll, BorderLayout.CENTER);
        panel.add(actions, BorderLayout.SOUTH);
        UiTheme.transparentPanels(panel);
        return panel;
    }

    private JComponent buildCenter() {
        table.setRowSorter(sorter);
        UiTheme.configureResultTable(table, row -> browse(model.get(row).url));
        table.setAutoCreateRowSorter(false);
        int[] widths = {140, 55, 60, 180, 500, 50, 80, 75, 170};
        for (int i = 0; i < widths.length; i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
        table.getColumnModel().getColumn(1).setCellRenderer(new LevelRenderer());
        table.getSelectionModel()
                .addListSelectionListener(
                        e -> {
                            if (!e.getValueIsAdjusting()) {
                                showSources();
                            }
                        });
        sorter.setRowFilter(
                new RowFilter<IssueTableModel, Integer>() {
                    @Override
                    public boolean include(
                            Entry<? extends IssueTableModel, ? extends Integer> entry) {
                        LinkRecord r = model.get(entry.getIdentifier());
                        Object selSite = siteFilterBox.getSelectedItem();
                        if (selSite != null
                                && !"全部站点".equals(selSite.toString())
                                && !selSite.toString().equals(r.site)) {
                            return false;
                        }
                        if (!matchesVisibility(
                                r,
                                selectedStatuses,
                                chkShowWarn.isSelected(),
                                chkShowOk.isSelected(),
                                chkShowExternal.isSelected())) return false;
                        String q = searchField.getText().trim().toLowerCase();
                        return q.isEmpty()
                                || r.url.toLowerCase().contains(q)
                                || (r.site != null && r.site.toLowerCase().contains(q))
                                || r.resultReason().toLowerCase().contains(q)
                                || String.valueOf(r.status).equals(q);
                    }
                });
        searchField
                .getDocument()
                .addDocumentListener(
                        new DocumentListener() {
                            public void insertUpdate(DocumentEvent e) {
                                sorter.sort();
                            }

                            public void removeUpdate(DocumentEvent e) {
                                sorter.sort();
                            }

                            public void changedUpdate(DocumentEvent e) {
                                sorter.sort();
                            }
                        });
        siteFilterBox.addActionListener(e -> sorter.sort());
        chkShowWarn.addActionListener(e -> sorter.sort());
        chkShowOk.addActionListener(e -> sorter.sort());
        chkShowExternal.addActionListener(e -> sorter.sort());

        statusFilterButton.addActionListener(
                e -> {
                    statusMenu.removeAll();
                    JMenuItem reset = new JMenuItem("全部状态码");
                    reset.addActionListener(
                            event -> {
                                selectedStatuses.clear();
                                updateStatusFilter();
                            });
                    statusMenu.add(reset);
                    for (Integer code : availableStatuses) {
                        JCheckBoxMenuItem item =
                                new JCheckBoxMenuItem(
                                        code > 0 ? code.toString() : "无响应 / 网络错误",
                                        selectedStatuses.contains(code));
                        item.addActionListener(
                                event -> {
                                    if (item.isSelected()) selectedStatuses.add(code);
                                    else selectedStatuses.remove(code);
                                    updateStatusFilter();
                                    statusMenu.show(
                                            statusFilterButton, 0, statusFilterButton.getHeight());
                                });
                        statusMenu.add(item);
                    }
                    statusMenu.show(statusFilterButton, 0, statusFilterButton.getHeight());
                });
        statusFilterButton.setToolTipText("可勾选多个状态码；与警告、正常链接、站外开关同时生效");

        searchField.setColumns(12);
        searchField.putClientProperty("JTextField.placeholderText", "搜索网址、原因或状态码");
        JPanel selectors = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        selectors.add(new JLabel("站点"));
        selectors.add(siteFilterBox);
        selectors.add(statusFilterButton);
        siteFilterBox.setPreferredSize(new Dimension(150, 34));
        JPanel visibility = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        visibility.add(chkShowWarn);
        visibility.add(chkShowOk);
        visibility.add(chkShowExternal);

        sourcesArea.setEditable(false);
        logArea.setEditable(false);
        sourcesArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        for (JTextArea area : new JTextArea[] {sourcesArea, logArea}) {
            area.setLineWrap(true);
            area.setWrapStyleWord(true);
            area.setMargin(new Insets(10, 10, 10, 10));
        }
        ResultDetailsPane detailsPane = new ResultDetailsPane(table, 9, model::get, row -> {
            showSources(model.get(row));
            return sourcesArea.getText();
        });
        JPanel operations = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        operations.add(btnRecheck);
        operations.add(btnCsv);
        JPanel content = UiTheme.resultPanel("链接检测", selectors, searchField, operations, visibility, table);
        detectionResults = new DetectionResultsPanel(content);
        detectionResults.configureReportSummaries(this::collectSummaries);
        java.util.function.Consumer<LinkRecord> reviewAction = record -> ManualReviewDialog.show(this, record, historyRunId,
                () -> { model.fireTableDataChanged(); showSources(); });
        detailsPane.configureReview(row -> !running && !savingHistory, row -> reviewAction.accept(model.get(row)));
        new ResultContextMenu(table, model::get, () -> !running && !savingHistory, reviewAction);
        detectionResults.configureReview(() -> !running && !savingHistory, reviewAction);
        return detectionResults;
    }

    /** 所有筛选条件取交集，状态码筛选不能绕过级别和站外显示开关。 */
    static boolean matchesVisibility(
            LinkRecord record,
            Set<Integer> statuses,
            boolean showWarnings,
            boolean showOk,
            boolean showExternal) {
        return (statuses.isEmpty() || statuses.contains(record.status))
                && (showWarnings || record.linkLevel() != LinkRecord.Level.WARN)
                && (showOk || record.linkLevel() != LinkRecord.Level.OK)
                && (showExternal || record.internal);
    }

    private void updateStatusFilter() {
        statusFilterButton.setText(
                selectedStatuses.isEmpty() ? "状态码：全部" : "状态码：已选 " + selectedStatuses.size() + " 项");
        sorter.sort();
    }

    private JComponent buildStatusBar() {
        JPanel p = UiTheme.card(new BorderLayout(10, 8));
        statusLabel.setFont(statusLabel.getFont().deriveFont(13f));
        JPanel status = new JPanel(new BorderLayout(12, 0));
        scanIndicator.setFont(scanIndicator.getFont().deriveFont(Font.BOLD));
        status.add(scanIndicator, BorderLayout.WEST);
        status.add(statusLabel, BorderLayout.CENTER);
        p.add(status, BorderLayout.CENTER);
        progress.setPreferredSize(new Dimension(0, 4));
        progress.setBorderPainted(false);
        progress.setStringPainted(false);
        progress.setVisible(false);
        progress.setToolTipText("扫描持续发现新链接，无法预估总量；当前进展见上方检测概览及状态说明。");
        p.add(progress, BorderLayout.SOUTH);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        JButton reviewRules = new JButton("人工规则…");
        reviewRules.addActionListener(e -> {
            if (running || savingHistory) { JOptionPane.showMessageDialog(this, "请在扫描和保存结束后管理规则。"); return; }
            ManualReviewDialog.manage(this, () -> { model.fireTableDataChanged(); showSources(); });
        });
        right.add(reviewRules);
        JButton timing = new JButton("耗时分析");
        timing.addActionListener(e -> {
            JDialog dialog = UiTheme.showResultDetails(this, "耗时分析（打开时的快照）", new TimingAnalysisPanel(collectSummaries()));
            dialog.setSize(1080, 640);
            dialog.setLocationRelativeTo(this);
        });
        right.add(timing);
        JButton logsButton = new JButton("运行日志");
        logsButton.addActionListener(e -> showRunLog());
        right.add(logsButton);
        right.add(btnSplitReport);
        right.add(btnReport);
        p.add(right, BorderLayout.EAST);
        btnReport.setText("导出汇总报告");
        btnSplitReport.setText("按站点导出");
        UiTheme.transparentPanels(p);
        return p;
    }

    private void showRunLog() {
        if (logFrame != null && logFrame.isDisplayable()) {
            logFrame.setExtendedState(logFrame.getExtendedState() & ~Frame.ICONIFIED);
            logFrame.toFront();
            return;
        }
        GraphicsConfiguration screen = getGraphicsConfiguration();
        Rectangle bounds = screen.getBounds();
        Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(screen);
        int width = Math.min(1200, bounds.width - insets.left - insets.right);
        int height = Math.min(760, bounds.height - insets.top - insets.bottom);
        logFrame = new JFrame("运行日志", screen);
        logFrame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        logFrame.setIconImages(getIconImages());
        logFrame.setContentPane(new JScrollPane(logArea));
        logFrame.setSize(width, height);
        logFrame.setLocationRelativeTo(this);
        logFrame.setVisible(true);
    }

    // ------------------------------------------------------------ 控制

    public void setStartUrl(String url) {
        urlsArea.setText(url);
    }

    private void pickFromSiteRepo() {
        List<String> picked = siteManagerPanel.showSelectDialog(this);
        if (picked == null) {
            return;
        }
        if (picked.isEmpty()) {
            JOptionPane.showMessageDialog(this, "未勾选任何网址");
            return;
        }
        String existing = urlsArea.getText().trim();
        boolean hasExisting =
                !existing.isEmpty()
                        && !existing.equalsIgnoreCase("https://")
                        && !existing.equalsIgnoreCase("http://");
        if (hasExisting) {
            Object[] opts = {"替换当前列表", "追加到列表", "取消"};
            int ans =
                    JOptionPane.showOptionDialog(
                            this,
                            "已选择 " + picked.size() + " 个网址，如何填入检测列表？",
                            "填入方式",
                            JOptionPane.YES_NO_CANCEL_OPTION,
                            JOptionPane.QUESTION_MESSAGE,
                            null,
                            opts,
                            opts[0]);
            if (ans == 2 || ans == JOptionPane.CLOSED_OPTION) {
                return;
            }
            if (ans == 1) {
                Set<String> merged = new LinkedHashSet<>();
                for (String s : existing.split("\\r?\\n")) {
                    if (!s.trim().isEmpty()) {
                        merged.add(s.trim());
                    }
                }
                merged.addAll(picked);
                urlsArea.setText(String.join("\n", merged));
                return;
            }
        }
        urlsArea.setText(String.join("\n", picked));
    }

    private void importUrlsFromFile() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("选择包含网址列表的 TXT 或 CSV 文件（每行一个网址）");
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File f = fc.getSelectedFile();
        try {
            List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
            StringBuilder sb = new StringBuilder();
            String existing = urlsArea.getText().trim();
            if (!existing.isEmpty()
                    && !existing.equalsIgnoreCase("https://")
                    && !existing.equalsIgnoreCase("http://")) {
                sb.append(existing).append('\n');
            }
            int added = 0;
            for (String line : lines) {
                line = line.replace("\uFEFF", "").trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                // 兼容 CSV 第一列或逗号分隔
                for (String token : line.split("[,;\\s]+")) {
                    token = token.replace("\"", "").trim();
                    if (token.isEmpty()) {
                        continue;
                    }
                    if (token.matches("(?i)^(https?://)?[a-z0-9.-]+\\.[a-z]{2,}(/.*)?$")) {
                        sb.append(token).append('\n');
                        added++;
                    }
                }
            }
            urlsArea.setText(sb.toString().trim());
            JOptionPane.showMessageDialog(this, "已从文件导入 " + added + " 个网站地址。");
        } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("MainFrame 操作异常", ex);
            JOptionPane.showMessageDialog(this, "读取文件失败：" + ex.getMessage());
        }
    }

    private List<String> parseInputUrls() {
        Set<String> normalized = new LinkedHashSet<>();
        for (String line : urlsArea.getText().split("\\r?\\n")) {
            line = line.trim();
            if (line.isEmpty()
                    || line.startsWith("#")
                    || line.equalsIgnoreCase("https://")
                    || line.equalsIgnoreCase("http://")) {
                continue;
            }
            String norm = UrlUtil.normalizeInput(line);
            if (norm == null) {
                JOptionPane.showMessageDialog(this, "网址格式不正确: " + line);
                return Collections.emptyList();
            }
            normalized.add(norm);
        }
        return new ArrayList<>(normalized);
    }

    private void startRecheck(ScanHistoryStore.Snapshot snapshot, String sourceId, String sourceName) {
        if (exitInProgress || running || savingHistory || clearingHistory || checkpointSaving) {
            JOptionPane.showMessageDialog(this, "请等待当前检测、历史保存或邮件发送结束后再复查。");
            return;
        }
        JCheckBox broken = new JCheckBox("失效链接", true);
        JCheckBox warnings = new JCheckBox("访问警告 / 敏感信息命中", true);
        JCheckBox incomplete = new JCheckBox("动态扫描未完成页面", true);
        JCheckBox skipConfirmed = new JCheckBox("跳过浏览器已确认可访问、且未命中敏感内容的警告", true);
        JLabel counts = new JLabel();
        JPanel form = new JPanel(new GridLayout(0, 1, 4, 8));
        form.add(new JLabel("选择整改复查范围；原结果保留，本次另存一条历史。"));
        for (var box : new JCheckBox[] {broken, warnings, incomplete, skipConfirmed}) form.add(box);
        form.add(counts);
        form.add(new JLabel("仅访问指定链接；接口通过一条原来源页自然触发，不重放 POST。"));
        form.add(new JLabel("未触发的接口标为未复现，需人工确认；必要时启用 Firefox 142，保留原并发及翻页设置。"));
        Runnable update = () -> {
            RecheckPlan plan = RecheckPlan.create(snapshot, sourceId, sourceName,
                    broken.isSelected(), warnings.isSelected(), incomplete.isSelected(), skipConfirmed.isSelected());
            counts.setText("复查目标 " + plan.targetCount() + " 个（接口 " + plan.networkCount()
                    + " 个），预计访问 " + plan.pageCount() + " 个页面。");
        };
        for (var box : new JCheckBox[] {broken, warnings, incomplete, skipConfirmed})
            box.addActionListener(e -> update.run());
        update.run();
        if (JOptionPane.showConfirmDialog(this, form, "重扫异常 · " + sourceName,
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        if (exitInProgress || running || savingHistory || clearingHistory || checkpointSaving) {
            JOptionPane.showMessageDialog(this, "已有任务启动，请等待其结束后再复查。");
            return;
        }
        RecheckPlan plan = RecheckPlan.create(snapshot, sourceId, sourceName,
                broken.isSelected(), warnings.isSelected(), incomplete.isSelected(), skipConfirmed.isSelected());
        if (plan.targetCount() == 0) {
            JOptionPane.showMessageDialog(this, "所选范围没有需要复查的异常项。");
            return;
        }
        List<String> urls = plan.sites.stream().map(site -> site.config.startUrl).toList();
        beginBatch(urls, plan.sites.get(0).config, plan);
        mainTabs.setSelectedIndex(0);
    }

    private void togglePause() {
        if (!running || batchTransition || savingHistory || batchFinalized || stoppingAll) return;
        batchPaused = !batchPaused;
        setRunning(true);
        for (Crawler crawler : allCrawlers()) {
            if (batchPaused) crawler.pause(); else crawler.resume();
        }
        if (!batchPaused && currentCrawler != null
                && (currentCrawler.summary().linksFinished || currentCrawler.summary().finished)) startNextSite();
        if (!checkpointSaving) saveCheckpoint();
    }

    private io.github.xunlian.storage.ScanCheckpointStore.Batch batchCheckpoint(
            List<Crawler> crawlers, List<Crawler.Checkpoint> seeds, int index, boolean paused) {
        var batch = new io.github.xunlian.storage.ScanCheckpointStore.Batch();
        batch.runId = historyRunId; batch.currentIndex = index; batch.paused = paused;
        batch.scheduledTask(activeScheduledTask);
        for (int i = 0; i < seeds.size(); i++)
            batch.sites.add(crawlers.get(i) == null ? seeds.get(i) : crawlers.get(i).checkpointForStorage());
        return batch;
    }

    /** 在后台依次结束检测、保存结果并关闭数据库；任何步骤失败均保留窗口。 */
    private void exitSafely(boolean keepCheckpoint) {
        if (exitInProgress) return;
        exitInProgress = true;
        closingWithCheckpoint = true;
        stoppingAll = true;
        if (schedulePanel != null) schedulePanel.setExitSuspended(true);
        setEnabled(false);
        statusLabel.setText("正在结束检测并保存数据，请稍候…");
        List<Crawler> crawlers = new ArrayList<>(batchCrawlers);
        List<Crawler.Checkpoint> seeds = new ArrayList<>(batchSites);
        int index = currentSiteIndex;
        String runId = historyRunId;
        var scheduled = activeScheduledTask;
        boolean wasRunning = running;
        boolean wasPaused = batchPaused;
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws Exception {
                if (keepCheckpoint && !exitCheckpointSaved) {
                    for (Crawler crawler : crawlers) if (crawler != null) crawler.pause();
                    var point = batchCheckpoint(crawlers, seeds, index, true);
                    point.runId = runId; point.scheduledTask(scheduled);
                    if (!checkpointStore.save(point)) throw new java.io.IOException("任务状态已变化，无法保存退出断点");
                    exitCheckpointSaved = true;
                    log("退出断点已保存，正在关闭检测线程。");
                }
                for (Crawler crawler : crawlers) if (crawler != null) crawler.stop();
                for (Crawler crawler : crawlers) if (crawler != null) crawler.awaitStopped();
                if (!keepCheckpoint) persistHistory(wasRunning || stoppingAll);
                io.github.xunlian.storage.AppDatabase.defaultDatabase().shutdown();
                return null;
            }
            @Override protected void done() {
                try {
                    get();
                    closeScheduledLog();
                    dispose();
                    System.exit(0);
                } catch (Exception ex) {
                    io.github.xunlian.util.AppLog.error("安全退出失败", ex);
                    exitInProgress = false;
                    setEnabled(true);
                    if (exitCheckpointSaved) {
                        btnStop.setEnabled(false);
                        btnPause.setEnabled(false);
                        btnSkipSite.setEnabled(false);
                    } else {
                        closingWithCheckpoint = false;
                        if (keepCheckpoint) {
                            stoppingAll = false;
                            if (!wasPaused)
                                for (Crawler crawler : crawlers) if (crawler != null) crawler.resume();
                        }
                        if (schedulePanel != null) schedulePanel.setExitSuspended(false);
                    }
                    statusLabel.setText("退出未完成，数据与窗口已保留，请重试。");
                    JOptionPane.showMessageDialog(MainFrame.this, "安全退出失败，已取消退出："
                            + (ex.getCause() == null ? ex.getMessage() : ex.getCause().getMessage()));
                }
            }
        }.execute();
    }

    private void saveCheckpoint() {
        if (checkpointSaving || historyRunId == null || batchSites.isEmpty() || batchFinalized) return;
        checkpointSaving = true;
        String runId = historyRunId;
        int index = currentSiteIndex; boolean paused = batchPaused;
        List<Crawler> crawlers = new ArrayList<>(batchCrawlers);
        List<Crawler.Checkpoint> seeds = new ArrayList<>(batchSites);
        var scheduled = activeScheduledTask;
        new SwingWorker<Boolean, Void>() {
            @Override protected Boolean doInBackground() throws Exception {
                var point = batchCheckpoint(crawlers, seeds, index, paused);
                point.runId = runId; point.scheduledId = null; point.scheduledTask(scheduled);
                return checkpointStore.save(point);
            }
            @Override protected void done() {
                checkpointSaving = false;
                try {
                    boolean saved = get();
                    if (saved) log("扫描断点已保存：变更明细 " + checkpointStore.lastChangedRecords() + " 条（每 20 秒自动保存；未完成页面恢复时重做）。");
                } catch (Exception ex) {
                    log("扫描断点保存失败，当前结果保留：" + ex.getMessage());
                }
                if (!closingWithCheckpoint) setRunning(running);
            }
        }.execute();
    }

    private void resumeHistory(ScanHistoryStore.Entry entry) {
        if (exitInProgress || running || savingHistory || checkpointSaving || clearingHistory) return;
        if (JOptionPane.showConfirmDialog(this, "继续原任务，沿用原配置及历史编号。未完成浏览器页面将从该页重新访问、翻页，并可能再次触发页面请求。",
                "恢复扫描", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        savingHistory = true; btnStart.setEnabled(false);
        new SwingWorker<io.github.xunlian.storage.ScanCheckpointStore.Batch, Void>() {
            private boolean claimed;
            @Override protected io.github.xunlian.storage.ScanCheckpointStore.Batch doInBackground() throws Exception {
                persistHistory(stoppingAll);
                var point = checkpointStore.load(entry.id());
                if (point == null) throw new java.io.IOException("此记录没有可恢复断点");
                checkpointStore.claim(entry.id()); claimed = true; return point;
            }
            @Override protected void done() {
                savingHistory = false;
                try {
                    var point = get();
                    var resumedTask = point.scheduledTask();
                    var resumedLog = resumedTask == null ? null : new ScheduledRunLog(
                            java.nio.file.Path.of(System.getProperty("user.dir"), "reports"), resumedTask);
                    historyRunId = point.runId; historySaved = false; batchFinalized = false;
                    batchPaused = false; stoppingAll = false; resultsArchived = false; closingWithCheckpoint = false;
                    activeRecheck = null; activeScheduledTask = resumedTask; scheduledRunLog = resumedLog;
                    batchSites.clear(); batchSites.addAll(point.sites); batchCrawlers.clear(); finishedCrawlers.clear();
                    siteQueue.clear(); model.clear(); availableStatuses.clear(); selectedStatuses.clear(); updateStatusFilter();
                    sourcesArea.setText(""); logArea.setText(""); logQueue.clear();
                    siteFilterBox.removeAllItems(); siteFilterBox.addItem("全部站点");
                    for (var site : point.sites) {
                        siteQueue.add(site.config.startUrl); batchCrawlers.add(null);
                        String host = site.summary != null && site.summary.site != null
                                ? site.summary.site : UrlUtil.siteLabel(site.config.startUrl);
                        if (((DefaultComboBoxModel<String>)siteFilterBox.getModel()).getIndexOf(host) < 0) siteFilterBox.addItem(host);
                    }
                    currentCrawler = null; currentSiteIndex = -1;
                    for (int i = 0; i < point.sites.size(); i++) {
                        var site = point.sites.get(i);
                        if (site.summary == null || !site.summary.finished) break;
                        Crawler complete = Crawler.restore(site, new Crawler.Listener() {
                            public void onIssue(LinkRecord record) {} public void onLog(String text) {}
                            public void onFinished(boolean stopped) {}
                        });
                        batchCrawlers.set(i, complete); finishedCrawlers.add(complete); currentSiteIndex = i;
                    }
                    for (LinkRecord record : collectRecords()) if (record.level != LinkRecord.Level.PENDING && record.level != LinkRecord.Level.SKIPPED) { model.add(record); availableStatuses.add(record.status); }
                    // 当前未完成站点的既有结果将在其恢复后补入表格。
                    baseConfig = point.sites.get(0).config;
                    urlsArea.setText(String.join("\n", siteQueue)); mainTabs.setSelectedIndex(0);
                    setRunning(true); log("从历史断点恢复：" + entry.name() + "；继续同一历史记录。");
                    startNextSite();
                    if (currentCrawler != null) for (LinkRecord record : currentCrawler.getAllRecords()) {
                        if (record.level != LinkRecord.Level.PENDING && record.level != LinkRecord.Level.SKIPPED) { model.add(record); availableStatuses.add(record.status); }
                    }
                } catch (Exception ex) {
                    if (claimed && entry.id().equals(historyRunId)) historySaved = true;
                    if (claimed) try { checkpointStore.release(entry.id()); }
                    catch (java.io.IOException releaseError) { log(releaseError.getMessage()); }
                    setRunning(false); JOptionPane.showMessageDialog(MainFrame.this, "恢复失败，断点保留：" + ex.getMessage());
                }
            }
        }.execute();
    }

    private void startBatchCrawl() {
        if (clearingHistory) return;
        List<String> urls = parseInputUrls();
        if (urls.isEmpty()) {
            JOptionPane.showMessageDialog(this, "请输入至少一个网站地址（每行一个）");
            return;
        }
        urlsArea.setText(String.join("\n", urls));

        CrawlConfig cfg = new CrawlConfig();
        cfg.startUrls = urls;
        try {
            settingsPanel.applyTo(cfg);
        } catch (IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(
                    this, ex.getMessage(), "参数有误", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            for (String line : cfg.excludes.split("\\r?\\n")) {
                line = line.trim();
                if (line.startsWith("#")) {
                    continue;
                }
                if (line.startsWith("regex:")) {
                    java.util.regex.Pattern.compile(line.substring(6).trim());
                }
            }
        } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("MainFrame 操作异常", ex);
            JOptionPane.showMessageDialog(this, "排除规则中的正则表达式有误：\n" + ex.getMessage());
            return;
        }

        beginBatch(urls, cfg);
    }

    private void startScheduledCrawl(ScheduledTask task) {
        setBatchTransition(true);
        boolean alreadyArchived = resultsArchived;
        new SwingWorker<CrawlConfig, Void>() {
            private File archived;
            private ScheduledRunLog runLog;

            @Override
            protected CrawlConfig doInBackground() throws Exception {
                if (!alreadyArchived) archived = archiveResults(null, null);
                CrawlConfig cfg = CrawlSettingsStore.defaultStore().load();
                CrawlSettingsStore.validate(cfg);
                cfg.startUrls = task.urls();
                runLog = new ScheduledRunLog(java.nio.file.Path.of(System.getProperty("user.dir"), "reports"), task);
                return cfg;
            }

            @Override
            protected void done() {
                markArchived(archived);
                try {
                    CrawlConfig cfg = get();
                    scheduledRunLog = runLog;
                    activeScheduledTask = task;
                    urlsArea.setText(String.join("\n", task.urls()));
                    beginBatch(task.urls(), cfg, null, task);
                } catch (Exception ex) {
                    scheduledStartFailed(task, ex);
                }
            }
        }.execute();
    }

    private void scheduledStartFailed(ScheduledTask task, Exception ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        io.github.xunlian.util.AppLog.error("定时任务启动失败", ex);
        closeScheduledLog();
        activeScheduledTask = null;
        setBatchTransition(false);
        schedulePanel.taskCompleted("任务启动失败：" + task.name() + "；" + cause.getMessage());
    }

    private File archiveResults(ScheduledRunLog runLog, ScheduledTask task) throws java.io.IOException {
        List<Crawler.Summary> summaries = collectSummaries();
        if (summaries.isEmpty()) return null;
        List<LinkRecord> issues = collectIssues();
        List<LinkRecord> records = collectRecords();
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS").format(new Date());
        File directory = runLog != null ? runLog.directory().toFile()
                : new File("reports", stamp + "_" + java.util.UUID.randomUUID().toString().substring(0, 8));
        java.nio.file.Files.createDirectories(directory.toPath());
        ReportExporter.exportHtml(new File(directory, "report.html"), issues, summaries, records);
        ReportExporter.exportCsv(new File(directory, "issues.csv"), issues);
        ReportExporter.exportCsv(new File(directory, "all-links.csv"), records);
        if (task != null)
            java.nio.file.Files.writeString(directory.toPath().resolve("task-id.txt"), task.id());
        return directory;
    }

    private void markArchived(File directory) {
        if (directory == null) return;
        resultsArchived = true;
        if (schedulePanel != null)
            schedulePanel.appendHistory("检测结果已保存：" + directory.getAbsolutePath());
    }

    private void setBatchTransition(boolean transitioning) {
        batchTransition = transitioning;
        setRunning(transitioning);
        if (transitioning) statusLabel.setText("正在准备批次或归档报告…");
        else if (batchSites.isEmpty()) statusLabel.setText("就绪");
    }

    private void beginBatch(List<String> urls, CrawlConfig cfg) {
        beginBatch(urls, cfg, null);
    }

    private void beginBatch(List<String> urls, CrawlConfig cfg, RecheckPlan recheck) {
        if (running || checkpointSaving || clearingHistory || exitInProgress) return;
        beginBatch(urls, cfg, recheck, null);
    }

    private void beginBatch(List<String> urls, CrawlConfig cfg, RecheckPlan recheck, ScheduledTask task) {
        setBatchTransition(true);
        List<Crawler.Checkpoint> prepared = new ArrayList<>();
        List<String> owners = recheck == null ? urls.stream().map(siteManagerPanel::findOwnerEmail).toList() : List.of();
        String previousRunId = historyRunId;
        boolean needsHistory = previousRunId != null && !historySaved;
        boolean previousStopped = stoppingAll;
        new SwingWorker<String, Void>() {
            private boolean previousSaved;
            private java.io.IOException checkpointFailure;

            @Override
            protected String doInBackground() throws Exception {
                for (int i = 0; i < urls.size(); i++) {
                    String url = urls.get(i);
                    Crawler.Checkpoint point = new Crawler.Checkpoint();
                    if (recheck == null) {
                        point.config = io.github.xunlian.storage.SiteCrawlSettingsStore.defaultStore().resolve(url, cfg);
                        point.config.ownerEmail = owners.get(i);
                    } else {
                        var plan = recheck.forStartUrl(url);
                        point.config = plan.config.copyForSite(url);
                        point.recheckTargets = plan.targets;
                        point.recheckFailures = plan.failedPages;
                        point.recheckSourceId = plan.sourceId;
                    }
                    point.contentSalt = io.github.xunlian.model.ContentScan.checkpointSalt();
                    prepared.add(point);
                }
                if (needsHistory) {
                    historyStore.save(previousRunId, collectSummaries(), collectRecords(), previousStopped);
                    previousSaved = true;
                }
                String runId = historyStore.start(
                        recheck != null ? "整改复查 · " + recheck.sourceName
                                : task == null ? String.join("、", urls) : task.name(),
                        recheck != null ? "异常复查" : task == null ? "手动检测" : "定时检测",
                        task == null ? null : task.id());
                var initial = new io.github.xunlian.storage.ScanCheckpointStore.Batch();
                initial.runId = runId;
                initial.currentIndex = -1;
                initial.scheduledTask(task);
                initial.sites.addAll(prepared);
                try {
                    if (!checkpointStore.save(initial))
                        checkpointFailure = new java.io.IOException("检测历史状态已变化");
                } catch (java.io.IOException ex) {
                    checkpointFailure = ex;
                }
                return runId;
            }

            @Override
            protected void done() {
                if (previousSaved) historySaved = true;
                try {
                    historyRunId = get();
                } catch (Exception ex) {
                    if (task != null) {
                        scheduledStartFailed(task, ex);
                    } else {
                        setBatchTransition(false);
                        io.github.xunlian.util.AppLog.error("批量检测启动失败", ex);
                        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                        JOptionPane.showMessageDialog(MainFrame.this, "无法启动批量检测，当前结果已保留：" + cause.getMessage());
                    }
                    return;
                }
                batchTransition = false;
                installBatch(urls, cfg, recheck, prepared);
                if (checkpointFailure != null)
                    log("初始断点保存失败，将继续检测并重试：" + checkpointFailure.getMessage());
                startNextSite();
            }
        }.execute();
    }

    private void installBatch(List<String> urls, CrawlConfig cfg, RecheckPlan recheck,
            List<Crawler.Checkpoint> prepared) {
        activeRecheck = recheck;
        batchPaused = false; closingWithCheckpoint = false;
        batchSites.clear(); batchSites.addAll(prepared);
        batchCrawlers.clear(); for (String url : urls) batchCrawlers.add(null);
        if (recheck != null) {
            chkShowOk.setSelected(true);
            chkShowWarn.setSelected(true);
            chkShowExternal.setSelected(true);
            searchField.setText("");
            urlsArea.setText(String.join("\n", urls));
        }
        historySaved = false;
        batchFinalized = false;
        resultsArchived = false;
        selectedStatuses.clear();
        availableStatuses.clear();
        updateStatusFilter();
        model.clear();
        sourcesArea.setText("");
        logArea.setText("");
        logQueue.clear();

        siteFilterBox.removeAllItems();
        siteFilterBox.addItem("全部站点");
        for (String u : urls) {
            String host = UrlUtil.siteLabel(u);
            if (((DefaultComboBoxModel<String>) siteFilterBox.getModel()).getIndexOf(host) < 0) {
                siteFilterBox.addItem(host);
            }
        }

        siteQueue.clear();
        siteQueue.addAll(urls);
        finishedCrawlers.clear();
        currentSiteIndex = -1;
        baseConfig = cfg;
        stoppingAll = false;

        setRunning(true);
        log("========== 启动批量检测，共 " + urls.size() + " 个网站 ==========");
    }

    private void startNextSite() {
        if (stoppingAll || closingWithCheckpoint || batchFinalized || batchPaused) return;
        int nextIdx = currentSiteIndex + 1;
        if (nextIdx >= siteQueue.size()) {
            finishBatchIfReady();
            return;
        }
        currentSiteIndex = nextIdx;
        String siteUrl = siteQueue.get(nextIdx);
        Crawler.Checkpoint sitePoint = batchSites.get(nextIdx);
        CrawlConfig siteCfg = sitePoint.config.copyForSite(siteUrl);
        log(
                String.format(
                        "---------- [%d/%d] 开始检测站点: %s %s----------",
                        nextIdx + 1,
                        siteQueue.size(),
                        siteUrl,
                        siteCfg.ownerEmail.isEmpty() ? "" : "(负责人: " + siteCfg.ownerEmail + ") "));

        log("本次参数来源：" + (activeRecheck == null ? siteCfg.settingsSource : "原扫描配置快照"));
        String batchId = historyRunId;
        Crawler.Listener scanListener = new Crawler.Listener() {
                            @Override
                            public void onChecked(LinkRecord rec) {
                                SwingUtilities.invokeLater(
                                        () -> {
                                             if (!java.util.Objects.equals(batchId, historyRunId)) return;
                                            availableStatuses.add(rec.status);
                                            model.add(rec);
                                        });
                            }

                            @Override
                            public void onIssue(LinkRecord rec) {}

                            @Override
                            public void onLog(String msg) {
                                log("[" + UrlUtil.hostOf(siteUrl) + "] " + msg);
                            }

                            @Override
                            public void onLinksFinished() {
                                SwingUtilities.invokeLater(() -> {
                                    if (!java.util.Objects.equals(batchId, historyRunId) || closingWithCheckpoint || stoppingAll || batchFinalized) return;
                                    if (currentSiteIndex == nextIdx && !batchPaused) startNextSite();
                                });
                            }

                            @Override
                            public void onFinished(boolean stopped) {
                                SwingUtilities.invokeLater(
                                        () -> {
                                            if (!java.util.Objects.equals(batchId, historyRunId) || closingWithCheckpoint || batchFinalized) return;
                                            Crawler owner = batchCrawlers.get(nextIdx);
                                            if (owner != null && !finishedCrawlers.contains(owner)) finishedCrawlers.add(owner);
                                            if (stoppingAll) return;
                                            if (stopped && currentSiteIndex == nextIdx && !batchPaused) startNextSite();
                                            finishBatchIfReady();
                                        });
                            }
                        };
        Crawler c = Crawler.restore(sitePoint, scanListener);
        currentCrawler = c; batchCrawlers.set(nextIdx, c);
        for (LinkRecord record : c.getAllRecords()) {
            if (record.level != LinkRecord.Level.PENDING && record.level != LinkRecord.Level.SKIPPED) {
                model.add(record); availableStatuses.add(record.status);
            }
        }
        btnSkipSite.setEnabled(siteQueue.size() > 1 && nextIdx < siteQueue.size() - 1);
        if (c.summary().finished) {
            finishedCrawlers.add(c);
            SwingUtilities.invokeLater(() -> {
                if (java.util.Objects.equals(batchId, historyRunId) && currentSiteIndex == nextIdx
                        && !batchPaused && !stoppingAll && !closingWithCheckpoint) startNextSite();
            });
            return;
        }
        c.start();
    }

    private void finishBatchIfReady() {
        if (stoppingAll || closingWithCheckpoint || batchFinalized) return;
        if (batchCrawlers.size() == siteQueue.size()
                && batchCrawlers.stream().allMatch(c -> c != null && c.summary().finished)) onAllSitesFinished(false);
    }

    private void skipCurrentSite() {
        Crawler c = currentCrawler;
        if (c != null && running && !batchTransition) {
            log("用户跳过当前站点: " + c.summary().startUrl);
            btnSkipSite.setEnabled(false);
            new Thread(c::stop, "skipper").start();
        }
    }

    private void stopAllCrawl() {
        if (batchTransition) return;
        stoppingAll = true; batchPaused = false;
        List<Crawler> crawlers = allCrawlers();
        btnStop.setEnabled(false);
        btnSkipSite.setEnabled(false);
        new Thread(() -> {
            for (Crawler crawler : crawlers) crawler.stop();
            SwingUtilities.invokeLater(() -> onAllSitesFinished(true));
        }, "stopper").start();
    }

    private void persistHistory(boolean stopped) throws java.io.IOException {
        if (historyRunId == null || historySaved) return;
        historyStore.save(historyRunId, collectSummaries(), collectRecords(), stopped);
        historySaved = true;
    }

    private void onAllSitesFinished(boolean stopped) {
        if (batchFinalized) return;
        batchFinalized = true; batchPaused = false;
        savingHistory = true;
        btnStop.setEnabled(false);
        btnSkipSite.setEnabled(false);
        String runId = historyRunId;
        List<Crawler> crawlers = new ArrayList<>(batchCrawlers);
        log("正在保存本次检测历史…");
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws Exception {
                for (Crawler crawler : crawlers) if (crawler != null) crawler.awaitStopped();
                historyStore.save(runId, collectSummaries(), collectRecords(), stopped);
                return null;
            }

            @Override
            protected void done() {
                try {
                    get();
                    historySaved = true;
                    log("检测历史已保存，可在历史记录中查看。");
                } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("MainFrame 操作异常", ex);
                    log("检测历史保存失败，结果仍在当前页面：" + ex.getMessage());
                    JOptionPane.showMessageDialog(
                            MainFrame.this, "历史保存失败，请重试或手动导出：" + ex.getMessage());
                }
                savingHistory = false;
                historyPanel.refresh();
                finishBatch(stopped);
            }
        }.execute();
    }

    private void finishBatch(boolean stopped) {
        setRunning(false);
        model.fireTableDataChanged();
        refreshUi();
        List<Crawler.Summary> summaries = collectSummaries();
        int totalChecked = summaries.stream().mapToInt(s -> s.checked).sum();
        int totalBroken = summaries.stream().mapToInt(s -> s.broken).sum();
        int totalWarn = summaries.stream().mapToInt(s -> s.warn).sum();

        log(
                String.format(
                        "批量检查%s：已检查 %d 个链接，失效 %d，警告 %d。可使用导出按钮保存报告。",
                        stopped ? "已停止" : "完成", totalChecked, totalBroken, totalWarn));
        if (activeScheduledTask != null) archiveScheduledBatch(activeScheduledTask, stopped, summaries);
    }

    private void archiveScheduledBatch(ScheduledTask task, boolean stopped, List<Crawler.Summary> summaries) {
        setBatchTransition(true);
        var runLog = scheduledRunLog;
        new SwingWorker<Void, Void>() {
            private File archived;
            private boolean archiveComplete;

            @Override
            protected Void doInBackground() throws Exception {
                archived = archiveResults(runLog, task);
                archiveComplete = true;
                if (task.emailNotification()) {
                    log("开始发送负责人报告邮件：" + task.name());
                    new ReportMailNotifier().notify(task, summaries, collectRecords(), runLog.directory(),
                            MailSettingsStore.defaultStore().load(), MainFrame.this::log);
                }
                return null;
            }

            @Override
            protected void done() {
                markArchived(archived);
                try {
                    get();
                } catch (Exception ex) {
                    io.github.xunlian.util.AppLog.error("定时任务归档或通知失败", ex);
                    Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                    if (archiveComplete) {
                        log("邮件提醒未完成，请检查邮件设置：" + cause.getMessage());
                    } else {
                        log("报告自动保存失败：" + cause.getMessage());
                        schedulePanel.appendHistory("报告自动保存失败，结果仍保留在检测页，请手动导出：" + cause.getMessage());
                    }
                }
                batchTransition = false;
                finishScheduledTask(task, stopped);
            }
        }.execute();
    }

    private void finishScheduledTask(ScheduledTask task, boolean stopped) {
        closeScheduledLog();
        activeScheduledTask = null;
        setRunning(false);
        schedulePanel.taskCompleted(
                "任务"
                        + (stopped ? "已停止" : "已完成")
                        + "："
                        + task.name()
                        + (task.emailNotification() ? "；邮件发送结果请查看执行日志" : ""));
    }

    private void setRunning(boolean r) {
        running = r;
        btnStart.setEnabled(!r && !clearingHistory && !checkpointSaving);
        btnRecheck.setEnabled(!r && !clearingHistory && !savingHistory && (currentCrawler != null || !finishedCrawlers.isEmpty()));
        btnStop.setEnabled(r && !batchTransition);
        btnPause.setEnabled(r && !batchTransition && !savingHistory && !batchFinalized);
        btnPause.setText(batchPaused ? "继续" : "暂停");
        btnSkipSite.setEnabled(r && !batchTransition && !batchPaused && !stoppingAll && currentSiteIndex < siteQueue.size() - 1);
        urlsArea.setEditable(!r);
        btnStart.setVisible(!r);
        sourceActions.setVisible(!r);
        executionActions.setVisible(r);
        btnAddUrls.setEnabled(!r);
        mainTabs.setEnabledAt(mainTabs.indexOfComponent(settingsPanel), !r);
        if (r && mainTabs.getSelectedComponent() == settingsPanel) mainTabs.setSelectedIndex(0);
        updateScanIndicator();
        boolean hasData = currentCrawler != null || !finishedCrawlers.isEmpty();
        btnRecheck.setVisible(!r && hasData);
        btnReport.setEnabled(hasData);
        btnSplitReport.setEnabled(hasData && siteQueue.size() > 1);
        btnCsv.setEnabled(hasData);
        revalidate();
        repaint();
    }

    private void log(String msg) {
        io.github.xunlian.util.AppLog.info(msg);
        String line = new SimpleDateFormat("HH:mm:ss").format(new Date()) + "  " + msg;
        logQueue.add(line);
        var runLog = scheduledRunLog;
        if (runLog != null) {
            try {
                runLog.append(line);
            } catch (java.io.IOException ex) {
                io.github.xunlian.util.AppLog.error("MainFrame 操作异常", ex);
                logQueue.add("保存定时任务日志失败：" + ex.getMessage());
            }
        }
    }

    private void updateScanIndicator() {
        boolean hasData = currentCrawler != null || !finishedCrawlers.isEmpty();
        String state = !running ? (hasData ? "已结束" : "就绪")
                : stoppingAll ? "停止中"
                : batchPaused ? (allCrawlers().stream().allMatch(c -> c.summary().finished || c.isQuiescent()) ? "已暂停" : "暂停中")
                : !batchCrawlers.isEmpty() && batchCrawlers.stream().allMatch(c -> c != null && (c.summary().linksFinished || c.summary().finished))
                        ? "后台校对中"
                : "扫描中";
        scanIndicator.setText(state);
        scanIndicator.setForeground(running ? (batchPaused ? UiTheme.AMBER : UiTheme.BLUE) : UiTheme.MUTED);
        progress.setIndeterminate(running && !batchPaused);
        progress.setVisible(running);
    }

    private void closeScheduledLog() {
        var runLog = scheduledRunLog;
        scheduledRunLog = null;
        if (runLog != null)
            try {
                runLog.close();
            } catch (java.io.IOException ex) {
                io.github.xunlian.util.AppLog.error("MainFrame 操作异常", ex);
                logQueue.add("关闭定时任务日志失败：" + ex.getMessage());
            }
    }

    private List<Crawler> allCrawlers() {
        return batchCrawlers.stream().filter(java.util.Objects::nonNull).collect(Collectors.toList());
    }

    private List<Crawler.Summary> collectSummaries() {
        if (batchSites.isEmpty()) return allCrawlers().stream().map(Crawler::summary).collect(Collectors.toList());
        List<Crawler.Summary> summaries = new ArrayList<>();
        for (int i = 0; i < batchSites.size(); i++) {
            Crawler crawler = batchCrawlers.get(i);
            Crawler.Checkpoint seed = batchSites.get(i);
            summaries.add(crawler != null ? crawler.summary() : seed.summary != null ? seed.summary
                    : Crawler.pendingSummary(seed.config, batchPaused, batchFinalized && stoppingAll));
        }
        return summaries;
    }

    private List<LinkRecord> collectRecords() {
        List<LinkRecord> records = new ArrayList<>();
        for (int i = 0; i < batchSites.size(); i++) {
            Crawler crawler = batchCrawlers.get(i);
            if (crawler != null) records.addAll(crawler.getAllRecords());
            else {
                records.addAll(batchSites.get(i).records.values());
                records.addAll(batchSites.get(i).excluded.values());
            }
        }
        for (LinkRecord record : records) io.github.xunlian.storage.ManualReviewStore.defaultStore().apply(record, historyRunId);
        return records;
    }

    private List<LinkRecord> collectIssues() {
        List<LinkRecord> out = new ArrayList<>();
        for (Crawler c : allCrawlers()) {
            out.addAll(c.getIssues());
        }
        for (LinkRecord record : out) io.github.xunlian.storage.ManualReviewStore.defaultStore().apply(record, historyRunId);
        return out;
    }

    /** 定时刷新：状态栏、日志、表格中的来源数 */
    private void refreshUi() {
        updateScanIndicator();
        if (detectionResults != null) {
            List<LinkRecord> records = new ArrayList<>();
            for (Crawler crawler : allCrawlers()) records.addAll(crawler.getAllRecords());
            detectionResults.refresh(records);
        }
        if (historyPanel != null)
            historyPanel.setApplicationBusy(exitInProgress || running || savingHistory || clearingHistory || checkpointSaving);
        List<Crawler.Summary> list = collectSummaries();
        if (!list.isEmpty()) {
            int pages = list.stream().mapToInt(s -> s.pagesParsed).sum();
            int rendered = list.stream().mapToInt(s -> s.renderedPages).sum();
            int httpQueued = list.stream().mapToInt(s -> s.httpQueued).sum();
            int httpActive = list.stream().mapToInt(s -> s.httpActive).sum();
            int browserQueued = list.stream().mapToInt(s -> s.browserQueued).sum();
            int browserActive = list.stream().mapToInt(s -> s.browserActive).sum();
            long duration = list.stream().mapToLong(s -> s.durationMs).sum();
            String siteProgress =
                    siteQueue.size() > 1
                            ? String.format(
                                    "站点 <b>%d/%d</b> &nbsp;|&nbsp; ",
                                    Math.min(currentSiteIndex + 1, siteQueue.size()),
                                    siteQueue.size())
                            : "";
            statusLabel.setText(
                    String.format(
                            "<html>%s%s解析 %d 页 · 渲染完成 %d 页 · 用时 %s<br>HTTP 运行 %d · 浏览器运行 %d · 已排除"
                                    + " %d · HTTP 等待 %d · 浏览器等待 %d<br>校对运行 %d · 校对等待 %d · 已处理快照 %d · 不完整/失败 %d · 最近完成 %s</html>",
                            batchPaused ? (allCrawlers().stream().allMatch(c -> c.summary().finished || c.isQuiescent()) ? "已暂停 · " : "暂停中（等待当前页面收尾） · ")
                                    : batchTransition
                                    ? "正在准备批次或归档报告 · "
                                    : running && list.stream().allMatch(s -> s.linksFinished || s.finished)
                                    ? "链接扫描全部结束，正在等待后台校对 · "
                                    : list.stream().anyMatch(s -> !s.renderFailures.isEmpty())
                                            ? "部分完成 / 动态扫描未完成 "
                                                    + list.stream()
                                                            .mapToInt(s -> s.renderFailures.size())
                                                            .sum()
                                                    + " 页 · "
                                            : "",
                            (list.stream().mapToInt(s -> s.recheckTargets).sum() > 0
                                    ? "异常复查：目标 " + list.stream().mapToInt(s -> s.recheckTargets).sum()
                                        + " · 已恢复 " + list.stream().mapToInt(s -> s.recheckRecovered).sum()
                                        + " · 仍需关注 " + list.stream().mapToInt(s -> s.recheckRemaining).sum()
                                        + (running ? " · 待复查/待确认 " : " · 未完成/未复现 ") + list.stream().mapToInt(s -> s.recheckUnverified).sum() + "<br>"
                                    : "") + siteProgress,
                            pages,
                            rendered,
                            ReportExporter.formatDuration(duration),
                            httpActive,
                            browserActive,
                            list.stream().mapToInt(s -> s.excluded).sum(), httpQueued, browserQueued,
                            list.stream().mapToInt(s -> s.textActive).sum(), list.stream().mapToInt(s -> s.textQueued).sum(),
                            list.stream().mapToInt(s -> s.textCompleted).sum(), list.stream().mapToInt(s -> s.textFailed).sum(),
                            list.stream().mapToLong(s -> s.lastTextCompletedAt).max().orElse(0) == 0 ? "暂无"
                                    : new SimpleDateFormat("HH:mm:ss").format(new Date(list.stream().mapToLong(s -> s.lastTextCompletedAt).max().orElse(0)))));
            if (running && model.getRowCount() > 0) {
                model.fireTableRowsUpdated(0, model.getRowCount() - 1);
            }
        }
        if (running) {
            showSources();
            if (table.getClientProperty("result.detailsPane") instanceof ResultDetailsPane pane) pane.refreshDetails();
        }
    }

    private void refreshLog() {
        if (!logQueue.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = logQueue.poll()) != null) {
                sb.append(line).append('\n');
            }
            logArea.append(sb.toString());
            int len = logArea.getDocument().getLength();
            if (len > 400_000) {
                logArea.replaceRange("", 0, len - 300_000);
            }
            logArea.setCaretPosition(logArea.getDocument().getLength());
        }
    }

    private LinkRecord selected() {
        int v = table.getSelectedRow();
        return v < 0 ? null : model.get(table.convertRowIndexToModel(v));
    }

    private String lastSourcesText = "";

    private void showSources() {
        showSources(selected());
    }

    private void showSources(LinkRecord r) {
        String text;
        if (r == null) {
            text = "";
        } else {
            StringBuilder sb = new StringBuilder();
            sb.append("所属站点：").append(r.site).append('\n');
            sb.append("检测链接：").append(r.url).append('\n');
            if (r.finalUrl != null && !r.finalUrl.equals(r.url)) {
                sb.append("跳转到：  ").append(r.finalUrl).append('\n');
            }
            if (r.browserNetwork)
                sb.append("请求类型：")
                        .append(r.requestType)
                        .append("；请求方式：")
                        .append(r.requestMethod)
                        .append('\n');
            sb.append("状态结果：")
                    .append(r.status > 0 ? r.status + " " : "")
                    .append(r.resultReason())
                    .append('\n');
            if (r.browserResult != null) {
                sb.append("浏览器复核：").append(r.browserResult).append('\n');
                if (r.browserFinalUrl != null)
                    sb.append("浏览器地址：").append(r.browserFinalUrl).append('\n');
            }
            if (r.accessRestriction != null)
                sb.append("原始 HTTP 验证证据：").append(r.accessRestriction).append('\n');
            if (r.recheckDetails() != null) sb.append("整改复查：").append(r.recheckDetails()).append('\n');
            sb.append("访问检测：").append(r.accessSummary()).append('\n');
            sb.append("动态扫描：").append(r.dynamicSummary()).append('\n');
            if (!r.urlAliases.isEmpty()) sb.append("规则合并地址：").append(r.urlAliases).append('\n');
            sb.append("人工处理：").append(r.manualDetails()).append('\n');
            sb.append("内容检测：").append(r.contentDetails()).append('\n');
            if (r.responseSnippet != null)
                sb.append("原始 HTTP 响应摘要：").append(r.responseSnippet).append('\n');
            sb.append("被 ").append(r.refCount.get()).append(" 个页面引用");
            if (r.refCount.get() > r.sources.size()) {
                sb.append("（仅显示前 ").append(r.sources.size()).append(" 个）");
            }
            sb.append("：\n\n");
            for (String s : r.sources) {
                sb.append("  ").append(r.sourceDisplay(s)).append('\n');
            }
            text = sb.toString();
        }
        if (!text.equals(lastSourcesText)) {
            lastSourcesText = text;
            sourcesArea.setText(text);
            sourcesArea.setCaretPosition(0);
        }
    }

    private void browse(String url) {
        UiTheme.openResultPage(this, url);
    }

    // ------------------------------------------------------------ 导出

    private void exportHtml() {
        List<Crawler.Summary> summaries = collectSummaries();
        if (summaries.isEmpty()) {
            return;
        }
        File f = ReportFiles.LINKS_HTML.choose(this, summaries);
        if (f == null) {
            return;
        }
        try {
            ReportExporter.exportHtml(f, collectIssues(), summaries, collectRecords());
            log("汇总报告已生成: " + f.getAbsolutePath());
            Desktop.getDesktop().open(f);
        } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("MainFrame 操作异常", ex);
            JOptionPane.showMessageDialog(this, "生成报告失败：" + ex.getMessage());
        }
    }

    private void exportPerSiteHtml() {
        List<Crawler> crawlers = allCrawlers();
        if (crawlers.isEmpty()) {
            return;
        }
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("选择保存各站点独立 HTML 报告的文件夹");
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File dir = fc.getSelectedFile();
        List<Crawler.Summary> summaries = collectSummaries();
        try {
            File summaryFile = ReportFiles.LINKS_HTML.availableFile(dir, summaries);
            ReportExporter.exportHtml(
                    summaryFile, collectIssues(), summaries, collectRecords());
            int count = 0;
            for (Crawler c : crawlers) {
                Crawler.Summary s = c.summary();
                File siteFile = ReportFiles.LINKS_HTML.availableFile(dir, List.of(s));
                ReportExporter.exportHtml(
                        siteFile, c.getIssues(), java.util.List.of(s), c.getAllRecords());
                count++;
            }
            log("已按站点导出 " + count + " 份独立报告及汇总报告至: " + dir.getAbsolutePath());
            JOptionPane.showMessageDialog(
                    this,
                    "成功导出 " + count + " 份单站点 HTML 报告 + 1 份汇总报告！\n保存目录：\n" + dir.getAbsolutePath());
            Desktop.getDesktop().open(summaryFile);
        } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("MainFrame 操作异常", ex);
            JOptionPane.showMessageDialog(this, "导出失败：" + ex.getMessage());
        }
    }

    private void exportCsv() {
        List<Crawler.Summary> summaries = collectSummaries();
        if (summaries.isEmpty()) {
            return;
        }
        File f = ReportFiles.LINKS_CSV.choose(this, summaries);
        if (f == null) {
            return;
        }
        try {
            ReportExporter.exportCsv(f, collectRecords());
            log("CSV 已导出: " + f.getAbsolutePath());
            JOptionPane.showMessageDialog(this, "已导出：\n" + f.getAbsolutePath());
        } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("MainFrame 操作异常", ex);
            JOptionPane.showMessageDialog(this, "导出失败：" + ex.getMessage());
        }
    }

    // ------------------------------------------------------------ 表格模型

    /**
     * 为检测结果表格保存链接记录并提供列数据。
     *
     * @author zanghaibin
     */
    private class IssueTableModel extends AbstractTableModel {
        private final String[] cols = {"所属站点", "级别", "状态码", "原因", "链接", "类型", "引用页面数", "耗时(ms)", "人工处理", "操作"};
        private final List<LinkRecord> rows = new ArrayList<>();
        private final Set<LinkRecord> indexed = Collections.newSetFromMap(new java.util.IdentityHashMap<>());

        void add(LinkRecord r) {
            io.github.xunlian.storage.ManualReviewStore.defaultStore().apply(r, historyRunId);
            if (!indexed.add(r)) {
                int row = rows.indexOf(r);
                if (row >= 0) fireTableRowsUpdated(row, row);
                sorter.sort(); // 复核改变级别后立即重新应用筛选，移出仅显示警告的列表。
                return;
            }
            rows.add(r);
            fireTableRowsInserted(rows.size() - 1, rows.size() - 1);
        }

        void clear() {
            indexed.clear(); rows.clear();
            fireTableDataChanged();
        }

        LinkRecord get(int i) {
            return rows.get(i);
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
        public String getColumnName(int c) {
            return cols[c];
        }

        @Override
        public Class<?> getColumnClass(int c) {
            return (c == 2 || c == 6 || c == 7) ? Integer.class : String.class;
        }

        @Override public boolean isCellEditable(int row, int column) { return column == 9; }

        @Override
        public Object getValueAt(int row, int col) {
            LinkRecord r = rows.get(row);
            switch (col) {
                case 0:
                    return r.site;
                case 1:
                    return r.linkLevel().label;
                case 2:
                    return r.status > 0 ? r.status : null;
                case 3:
                    return r.resultReason();
                case 4:
                    return r.url;
                case 5:
                    return r.typeText();
                case 6:
                    return r.refCount.get();
                case 7:
                    return (int) r.elapsedMs;
                case 8:
                    io.github.xunlian.storage.ManualReviewStore.defaultStore().apply(r, historyRunId);
                    return r.manualSummary();
                case 9:
                    return "查看详情";
                default:
                    return null;
            }
        }
    }

    /**
     * 根据链接检查级别绘制结果表格的状态文本。
     *
     * @author zanghaibin
     */
    private static class LevelRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(
                JTable t, Object v, boolean sel, boolean focus, int row, int col) {
            Component c = super.getTableCellRendererComponent(t, v, sel, focus, row, col);
            setHorizontalAlignment(CENTER);
            if (!sel) {
                if ("失效".equals(v)) {
                    c.setForeground(UiTheme.RED);
                    c.setBackground(new Color(0xFEF3F2));
                } else if ("警告".equals(v)) {
                    c.setForeground(UiTheme.AMBER);
                    c.setBackground(new Color(0xFFFAEB));
                } else if ("正常".equals(v)) {
                    c.setForeground(new Color(0x027A48));
                    c.setBackground(new Color(0xECFDF3));
                } else {
                    c.setForeground(t.getForeground());
                    c.setBackground(t.getBackground());
                }
            }
            return c;
        }
    }
}
