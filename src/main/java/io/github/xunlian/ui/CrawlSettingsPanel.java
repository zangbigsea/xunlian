package io.github.xunlian.ui;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.storage.CrawlSettingsStore;

import java.awt.*;

import javax.swing.*;

/**
 * 提供分组的检测参数编辑面板，并将界面参数映射为爬取配置。
 *
 * @author zanghaibin
 */
public class CrawlSettingsPanel extends JPanel {
    private final CrawlSettingsStore store = CrawlSettingsStore.defaultStore();
    private final JLabel settingsStatus = new JLabel("修改后本次生效；保存为默认后，重启自动加载。");    private final JSpinner threadsSpin = new JSpinner(new SpinnerNumberModel(4, 1, 128, 1));
    private final JSpinner depthSpin = new JSpinner(new SpinnerNumberModel(0, 0, 1000, 1));
    private final JSpinner pagesSpin =
            new JSpinner(new SpinnerNumberModel(50000, 0, 10_000_000, 1000));
    private final JSpinner timeoutSpin = new JSpinner(new SpinnerNumberModel(15, 1, 300, 1));
    private final JSpinner delaySpin = new JSpinner(new SpinnerNumberModel(300, 0, 60000, 100));

    private final JComboBox<CrawlConfig.RenderMode> renderModeBox =
            new JComboBox<>(CrawlConfig.RenderMode.values());
    private final JSpinner browserCountSpin = new JSpinner(new SpinnerNumberModel(1, 1, 8, 1));
    private final JSpinner maxPagingSpin = new JSpinner(new SpinnerNumberModel(200, 0, 5000, 10));
    private final JCheckBox chkShowBrowser = new JCheckBox("显示Firefox 142窗口(调试)", false);

    private final JCheckBox chkExternal = new JCheckBox("检查站外链接", true);
    private final JCheckBox chkSensitive = new JCheckBox("检测完整源码中的身份证号/手机号", true);
    private final JCheckBox chkResources = new JCheckBox("检查图片/JS/CSS标签", false);
    private final JCheckBox chkSubdomain = new JCheckBox("子域名视为站内", false);
    private final JCheckBox chkInsecure = new JCheckBox("忽略HTTPS证书错误", false);
    private final JTextArea excludeArea = new JTextArea(CrawlConfig.DEFAULT_EXCLUDES, 4, 40);
    private final JButton btnResetExcludes = new JButton("恢复默认排除规则");

    private final JTextArea forcePathsArea = new JTextArea(4, 40);
    private final JTextArea ignoreParamsArea = new JTextArea(4, 40);
    private final JSpinner renderWaitSpin = new JSpinner(new SpinnerNumberModel(8000, 500, 300000, 500));
    private CrawlConfig loadedConfig = new CrawlConfig();
    private final boolean defaults;
    private final TextDetectionSettingsPanel textDetection;

    public CrawlSettingsPanel() { this(true); }

    public CrawlSettingsPanel(boolean defaults) {
        this(defaults, new io.github.xunlian.storage.DetectWordStore(
                io.github.xunlian.storage.AppDatabase.defaultDatabase()));
    }

    /** 供测试注入独立词库存储；defaults 为 false 时不读取默认设置。 */
    CrawlSettingsPanel(boolean defaults, io.github.xunlian.storage.DetectWordStore wordStore) {
        super(new BorderLayout(12, 16));
        this.defaults = defaults;
        textDetection = new TextDetectionSettingsPanel(wordStore, false);
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        settingsStatus.setForeground(UiTheme.MUTED);
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab(
                "检测范围",
                form(
                        "最大深度（0 为不限）",
                        depthSpin,
                        "单站最大解析页数（0 为不限）",
                        pagesSpin,
                        "站外链接",
                        chkExternal,
                        "静态资源（含 CSS 引用）",
                        chkResources,
                        "敏感内容检测",
                        chkSensitive,
                        "包含子域名",
                        chkSubdomain));
        tabs.addTab(
                "请求策略",
                form(
                        "并发线程数",
                        threadsSpin,
                        "超时（秒）",
                        timeoutSpin,
                        "每线程请求间隔（毫秒）",
                        delaySpin,
                        "HTTPS 证书",
                        chkInsecure));
        tabs.addTab(
                "动态渲染",
                form(
                        "渲染模式",
                        renderModeBox,
                        "Firefox 142 实例数",
                        browserCountSpin,
                        "每页翻页 / 加载次数",
                        maxPagingSpin,
                        "内容稳定等待（毫秒）",
                        renderWaitSpin,
                        "调试",
                        chkShowBrowser));
        JPanel exclusions = ruleEditor("URL 排除规则", excludeArea,
                "<html>用途：跳过无需检查的链接。每行一条，命中任意一条即排除；匹配完整 URL（含查询参数）。<br>"
                        + "普通文本：<code>/archive/</code> 表示 URL 包含该文本；正则：<code>regex:(?i)\\.pdf(\\?.*)?$</code> 排除 PDF。<br>"
                        + "空行及 # 开头的整行注释不生效。规则过宽可能漏检；要检测某类资源，请同时检查“检测范围”的开关。</html>",
                "排除规则 · 配置说明", "用途与填写方式\n跳过无需检查的链接。每行一条规则，多条规则之间是“或”的关系，命中任意一条即排除。\n"
                        + "规则匹配完整 URL，包括协议、域名、路径和查询参数；与“强制渲染路径”仅匹配路径不同。\n\n"
                        + "普通文本规则\n/archive/\n表示 URL 中包含 /archive/ 就排除，例如 https://example.test/archive/2025.html。\n"
                        + "普通文本区分大小写，不支持 * 通配符；*.pdf 不表示所有 PDF 文件。\n\n"
                        + "正则规则（可复制，每行一条）\n# 排除 PDF 文件，不区分大小写，允许携带查询参数\nregex:(?i)\\.pdf(\\?.*)?$\n\n"
                        + "上例可匹配 /files/report.pdf 和 /files/report.PDF?download=1。\n"
                        + "regex: 表示后面是正则表达式；(?i) 表示不区分大小写；\\. 表示普通小数点；(\\?.*)? 表示可选查询参数；$ 表示结尾。\n\n"
                        + "注释\n空行和以 # 开头的整行会被忽略。注释放在单独一行，不要追加在规则末尾。\n\n"
                        + "默认规则与检测范围\n默认排除常见图片、JS/CSS/字体、音视频、压缩包和安装程序。\n"
                        + "若要检查图片或 JS/CSS 等资源，需在“检测范围”勾选“检查图片/JS/CSS标签”，并移除相应排除规则。\n"
                        + "清空排除规则只表示不再按这些规则排除，其他检测范围限制仍然生效；扫描入口不因 URL 排除规则而跳过。\n\n"
                        + "排除结果\n命中链接会标为“已排除”，不作为正常链接或失效链接。浏览器中的排除规则不阻止页面自身发起网络请求。\n\n"
                        + "配置建议\n从具体目录或扩展名开始，避免只填 /、http、. 等过宽规则，以免大量链接被排除而漏检。\n"
                        + "“恢复默认排除规则”会替换当前编辑框内容；如需保留自定义规则，请先复制备份。修改与保存方式和其他检测设置相同。");
        btnResetExcludes.addActionListener(e -> excludeArea.setText(CrawlConfig.DEFAULT_EXCLUDES));
        exclusions.add(btnResetExcludes, BorderLayout.SOUTH);
        tabs.addTab("排除规则", exclusions);
        JPanel rules = new JPanel(new GridLayout(2, 1, 8, 12));
        JPanel paths = ruleEditor("强制渲染路径正则", forcePathsArea,
                "<html>适用：自动识别不到的动态页面。每行一条正则，只匹配路径，不写域名或 regex: 前缀。<br>"
                        + "示例：<code>^/news/</code> 匹配新闻目录；<code>^/index\\.html$</code> 匹配指定页面。<br>"
                        + "先在“动态渲染”选择“自动”；关闭模式不生效，全部模式无需填写。留空按默认策略判断。</html>",
                "强制渲染路径 · 配置说明", "用途\n自动识别没有触发 Firefox 142、但页面内容需要 JavaScript 加载时，可用路径规则补充。\n\n"
                        + "配置步骤\n1. 在“动态渲染”中选择“自动”。\n2. 从目标网址中找到路径部分，例如 https://example.test/news/list.html 的路径是 /news/list.html。\n"
                        + "3. 每行填写一条正则表达式；多条规则命中任意一条即可。不要填写域名、查询参数或 regex: 前缀。\n\n"
                        + "可复制示例（每行一条）\n^/news/\n^/index\\.html$\n\n"
                        + "示例含义\n^/news/：路径以 /news/ 开头，例如 /news/list.html。\n^/index\\.html$：仅匹配 /index.html；\\. 表示普通的小数点。\n"
                        + "^ 表示开头，$ 表示结尾；未加锚点时会在路径中查找匹配。\n\n"
                        + "生效范围\n仅补充自动渲染判断，不会绕过深度、页数、排除规则等扫描范围限制。关闭渲染时不生效；全部渲染模式无需配置。\n"
                        + "留空仍使用默认判断；支持空行及以 # 开头的整行注释。");
        JPanel params = ruleEditor("站内普通链接去重 · 忽略参数", ignoreParamsArea,
                "<html>适用：同一页面仅跟踪参数不同而重复扫描。每行一个参数名，区分大小写。<br>"
                        + "示例：<code>utm_source</code>、<code>utm_medium</code>（分两行填写，不写 ?、= 或参数值）。<br>"
                        + "确认参数不影响内容后再忽略；勿填 page、keyword、id、token 等分页、检索、标识或签名参数。</html>",
                "忽略参数去重 · 配置说明", "用途\n减少仅跟踪参数不同的站内普通链接重复扫描。配置前先确认：修改这个参数不会改变页面内容或访问权限。\n\n"
                        + "填写方式\n每行一个完整参数名，精确匹配并区分大小写。不支持通配符或正则；不要填写完整网址、问号、等号或参数值。\n\n"
                        + "可复制示例（确认适用后，每行一条）\nutm_source\nutm_medium\n\n"
                        + "合并示例\n配置 utm_source 后：\n/news?id=42&utm_source=a\n/news?id=42&utm_source=b\n"
                        + "这两个地址按同一去重键 /news?id=42 合并；实际检测仍使用保留的原始地址，不会把参数从请求地址中删除。\n\n"
                        + "不应忽略的参数\npage、pageNo：可能切换分页。\nq、keyword：可能改变检索结果。\nid：可能代表不同文章或资源。\ntoken、sign：可能影响认证或签名。\n"
                        + "误忽略这些参数可能合并不同页面，造成漏检。不能确认时保持留空。\n\n"
                        + "生效范围\n仅对站内普通链接去重，不合并站外链接或浏览器采集的 XHR/fetch 接口请求。留空不额外忽略参数；支持空行及以 # 开头的整行注释。");
        rules.add(paths); rules.add(params); tabs.addTab("路径与去重", rules);
        tabs.addTab("错敏词检测", textDetection);
        add(settingsStatus, BorderLayout.NORTH);
        add(tabs, BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        JButton reset = new JButton("还原初始设置");
        JButton save = new JButton("保存为默认");
        UiTheme.primary(save);
        reset.setToolTipText("恢复程序内置参数，并保存为以后启动的默认设置");
        reset.addActionListener(e -> saveDefaults(true));
        save.addActionListener(e -> saveDefaults(false));
        actions.add(reset);
        actions.add(save);
        if (defaults) add(actions, BorderLayout.SOUTH);
        else settingsStatus.setText("独立配置覆盖任务参数；点击对话框“保存”后生效。路径、查询参数规则默认留空。");
        setPreferredSize(new Dimension(720, 440));
        if (!defaults) return;
        try {
            loadFrom(store.load());
        } catch (java.io.IOException ex) {
                io.github.xunlian.util.AppLog.error("CrawlSettingsPanel 操作异常", ex);
            loadFrom(new CrawlConfig());
            settingsStatus.setText("读取默认设置失败，当前使用初始参数；已保存配置未覆盖。");
            SwingUtilities.invokeLater(
                    () ->
                            JOptionPane.showMessageDialog(
                                    this, ex.getMessage(), "读取设置失败", JOptionPane.WARNING_MESSAGE));
        }
    }

    private void saveDefaults(boolean reset) {
        try {
            CrawlConfig config = new CrawlConfig();
            if (!reset) applyTo(config);
            store.save(config);
            if (reset) loadFrom(config);
            settingsStatus.setText(reset ? "已还原初始设置，并保存为默认。" : "已保存为默认，重启后自动加载。");
        } catch (java.io.IOException | IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(
                    this, "保存设置失败：" + ex.getMessage(), "保存失败", JOptionPane.WARNING_MESSAGE);
        }
    }

    /** 释放词库编辑草稿；编辑对话框关闭后调用。 */
    public void discardWordDraft() { textDetection.discardWordDraft(); }

    private JPanel ruleEditor(String title, JTextArea input, String hint, String helpTitle, String helpText) {
        JPanel panel = new JPanel(new BorderLayout(0, 6));
        JPanel header = new JPanel(new BorderLayout(8, 4));
        JPanel heading = new JPanel(new BorderLayout());
        heading.add(UiTheme.title(title, 14), BorderLayout.WEST);
        JButton help = new JButton("配置示例与说明");
        help.putClientProperty("JButton.buttonType", "borderless");
        help.setForeground(UiTheme.BLUE);
        help.setMargin(new Insets(0, 4, 0, 4));
        help.addActionListener(e -> UiTheme.showResultDetails(this, helpTitle, helpText));
        heading.add(help, BorderLayout.EAST);
        header.add(heading, BorderLayout.NORTH);
        header.add(UiTheme.muted(hint), BorderLayout.CENTER);
        panel.add(header, BorderLayout.NORTH);
        input.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        input.setMargin(new Insets(6, 8, 6, 8));
        panel.add(new JScrollPane(input), BorderLayout.CENTER);
        return panel;
    }

    /** 将检测参数加载到设置表单；站点模式以配置主机名的词库为编辑底稿。 */
    public void loadFrom(CrawlConfig cfg) {
        loadedConfig = cfg;
        textDetection.loadFrom(cfg.textDetection, defaults ? ""
                : io.github.xunlian.util.UrlUtil.hostOf(cfg.startUrl == null ? "" : cfg.startUrl));
        forcePathsArea.setText(cfg.forceRenderPaths);
        ignoreParamsArea.setText(cfg.ignoredQueryParameters);
        renderWaitSpin.setValue(cfg.renderWaitMs);
        threadsSpin.setValue(cfg.threads);
        depthSpin.setValue(cfg.maxDepth);
        pagesSpin.setValue(cfg.maxPages);
        timeoutSpin.setValue(cfg.timeoutMs / 1000);
        delaySpin.setValue(cfg.delayMs);
        renderModeBox.setSelectedItem(cfg.renderMode);
        browserCountSpin.setValue(cfg.browserCount);
        maxPagingSpin.setValue(cfg.maxPaginationClicks);
        chkShowBrowser.setSelected(cfg.showBrowser);
        chkExternal.setSelected(cfg.checkExternal);
        chkResources.setSelected(cfg.checkResources);
        chkSensitive.setSelected(cfg.checkSensitiveContent);
        chkSubdomain.setSelected(cfg.includeSubdomains);
        chkInsecure.setSelected(cfg.insecure);
        excludeArea.setText(cfg.excludes);
    }

    private JPanel form(Object... entries) {
        return UiTheme.settingsForm(entries);
    }

    /** 验证表单内容，并将设置应用到指定配置。 */
    public void applyTo(CrawlConfig cfg) {
        for (JSpinner spinner :
                new JSpinner[] {
                    threadsSpin,
                    depthSpin,
                    pagesSpin,
                    timeoutSpin,
                    delaySpin,
                    browserCountSpin,
                    maxPagingSpin, renderWaitSpin
                }) {
            try {
                spinner.commitEdit();
            } catch (java.text.ParseException ex) {
                spinner.requestFocusInWindow();
                throw new IllegalArgumentException("检测参数必须是范围内的整数，请打开检测设置检查输入。", ex);
            }
        }
        cfg.firefoxPath = loadedConfig.firefoxPath;
        cfg.geckoDriverPath = loadedConfig.geckoDriverPath;
        cfg.chromePath = loadedConfig.chromePath;
        cfg.textDetection = textDetection.config();
        cfg.chromeDriverPath = loadedConfig.chromeDriverPath;
        cfg.forceRenderPaths = forcePathsArea.getText();
        cfg.ignoredQueryParameters = ignoreParamsArea.getText();
        cfg.renderWaitMs = (Integer) renderWaitSpin.getValue();
        cfg.threads = (Integer) threadsSpin.getValue();
        cfg.maxDepth = (Integer) depthSpin.getValue();
        cfg.maxPages = (Integer) pagesSpin.getValue();
        cfg.timeoutMs = (Integer) timeoutSpin.getValue() * 1000;
        cfg.delayMs = (Integer) delaySpin.getValue();
        cfg.renderMode = (CrawlConfig.RenderMode) renderModeBox.getSelectedItem();
        cfg.browserCount = (Integer) browserCountSpin.getValue();
        cfg.maxPaginationClicks = (Integer) maxPagingSpin.getValue();
        cfg.showBrowser = chkShowBrowser.isSelected();
        cfg.checkExternal = chkExternal.isSelected();
        cfg.checkResources = chkResources.isSelected();
        cfg.checkSensitiveContent = chkSensitive.isSelected();
        cfg.includeSubdomains = chkSubdomain.isSelected();
        cfg.insecure = chkInsecure.isSelected();
        cfg.excludes = excludeArea.getText();
        CrawlSettingsStore.validate(cfg);
    }
}
