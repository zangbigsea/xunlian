package io.github.xunlian.browser;

import io.github.xunlian.crawler.CssLinkExtractor;
import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.http.AccessChallenge;
import io.github.xunlian.util.UrlUtil;

import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.firefox.FirefoxDriver;
import org.openqa.selenium.firefox.GeckoDriverService;
import org.openqa.selenium.firefox.FirefoxOptions;
import org.openqa.selenium.json.Json;

import java.io.Closeable;
import java.io.File;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Firefox 142 浏览器实例池，用于渲染 Vue/React 等动态页面， 并自动切换栏目 Tab、循环点击“下一页”按钮提取全部分页链接。
 *
 * @author zanghaibin
 */
public class BrowserPool implements Closeable {

    private final CrawlConfig cfg;
    private io.github.xunlian.text.TextDetectionEngine textEngine;
    private final ThreadLocal<Consumer<io.github.xunlian.text.TextDetectionEngine.PreparedText>> textSinks = new ThreadLocal<>();
    private final ThreadLocal<String> linkLocation = new ThreadLocal<>();

    /** 返回当前链接回调对应的动态栏目和分页位置。 */
    public String currentLinkLocation() {
        return linkLocation.get();
    }

    /** 将动态快照交给调用方的校对队列，浏览器不等待模型请求完成。 */
    public RenderResult renderAndExtract(String url, Consumer<String> onLink,
            java.util.function.Predicate<List<BrowserNetworkRequest>> complete,
            Consumer<io.github.xunlian.text.TextDetectionEngine.PreparedText> textSink) throws InterruptedException {
        textSinks.set(textSink);
        try { return complete == null ? renderAndExtract(url, onLink) : renderAndExtract(url, onLink, complete); }
        finally { textSinks.remove(); }
    }

    private java.util.function.Predicate<String> contentScope = this::defaultContentScope;

    private boolean defaultContentScope(String url) {
        return
            UrlUtil.sameSite(UrlUtil.hostOf(url), UrlUtil.hostOf(cfg.startUrl))
                    || cfg.includeSubdomains && UrlUtil.hostOf(url).endsWith("." + UrlUtil.hostOf(cfg.startUrl));
    }

    /** 按当前任务的站内范围限制正文检测，接口访问证据仍然采集。 */
    public void useContentScope(java.util.function.Predicate<String> scope) { contentScope = scope; }

    /** 同一巡检任务共享校对缓存，避免静态和动态快照重复调用模型。 */
    public void useTextDetectionEngine(io.github.xunlian.text.TextDetectionEngine engine) { this.textEngine = engine; }
    private final Consumer<String> logger;
    private final BlockingQueue<WebDriver> idle;
    private final List<WebDriver> all = Collections.synchronizedList(new ArrayList<>());
    private final Map<WebDriver, FirefoxNetwork> firefoxNetworks = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile boolean closed = false;
    private volatile boolean initFailed = false;
    private volatile String initFailure = "浏览器不可用";

    /** 注入钩子：跟踪未完成的 fetch / XHR 请求数，以及捕获 JSON 响应中的 URL 字段 */
    private static final String HOOK_JS = loadScript("/browser/observe-page.js");
    private static final String PAGE_READY_JS = loadScript("/browser/page-ready.js");

    /** 提取当前 DOM 中所有链接 + 拦截到的 API URL */
    private static final String EXTRACT_LINKS_JS =
            "var includeRes = arguments[0];var out = [];function push(u) { if (u && typeof u ==="
                + " 'string') out.push(u); }document.querySelectorAll('a[href],"
                + " area[href]').forEach(function(e){ push(e.href);"
                + " });document.querySelectorAll('iframe[src], frame[src]').forEach(function(e){"
                + " push(e.src); });if (includeRes) {  document.querySelectorAll('img[src],"
                + " script[src], source[src], video[src], audio[src],"
                + " embed[src]').forEach(function(e){ push(e.src); }); "
                + " document.querySelectorAll('img[srcset], source[srcset]').forEach(function(e){"
                + "    var ss = e.getAttribute('srcset') || '';"
                + "    ss.split(',').forEach(function(part){"
                + "      var cand = part.trim().split(/\\s+/)[0];"
                + "      if (cand) { try { push(new URL(cand, document.baseURI).href); } catch(err) {} }"
                + "    });"
                + "  });"
                + " document.querySelectorAll('link[href]').forEach(function(e){    var rel ="
                + " (e.getAttribute('rel') || '').toLowerCase();    if (rel.indexOf('preconnect') <"
                + " 0 && rel.indexOf('dns-prefetch') < 0) push(e.href);  });}if (window.__lcApiUrls"
                + " && window.__lcApiUrls.length) {  for (var i = 0; i < window.__lcApiUrls.length;"
                + " i++) {    try { push(new URL(window.__lcApiUrls[i], document.baseURI).href); }"
                + " catch(e) {}  }  window.__lcApiUrls = [];}return out;";

    /**
     * 查找并点击“下一页”按钮。 兼容 Element-UI (button.btn-next)、Ant Design (.ant-pagination-next)、 Layui
     * (.layui-laypage-next)、Bootstrap 及常见中文“下一页 / 下页 / > / ›”按钮。 返回 true 表示成功触发点击；返回 false
     * 表示没有下一页或已到末页。
     */
    private static final String CLICK_NEXT_JS = loadScript("/browser/click-next.js");
    private static final String PAGINATION_SIGNATURE_JS = loadScript("/browser/pagination-signature.js");
    private static final String VISIBLE_CAPTCHA_JS = """
            const prompt = document.querySelector('.captcha-container input#__captcha');
            return !!prompt && prompt.getClientRects().length > 0
                && getComputedStyle(prompt).visibility === 'visible';
            """;

    private static String loadScript(String path) {
        try (var input = BrowserPool.class.getResourceAsStream(path)) {
            if (input == null) throw new IllegalStateException("找不到浏览器脚本：" + path);
            return new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException ex) {
                io.github.xunlian.util.AppLog.error("BrowserPool 操作异常", ex);
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /**
     * 查找页面中尚未点击过的栏目切换 Tab（例如栏目页顶部的分类切换标签）， 每次调用点击下一个未访问的 Tab，返回该 Tab 名称；全部点完返回
     * null。
     */
    private static final String CLICK_NEXT_TAB_JS =
            "if (!window.__lcVisitedTabs) window.__lcVisitedTabs = {};function isVisible(el) {  if"
                + " (!el) return false;  var st = window.getComputedStyle(el);  if (st.display ==="
                + " 'none' || st.visibility === 'hidden') return false;  var r ="
                + " el.getBoundingClientRect();  return r.width > 0 && r.height > 0;}var tabs ="
                + " document.querySelectorAll('.tab-wrapper > span, .tab-wrapper > li,"
                + " .el-tabs__item, .ant-tabs-tab, .nav-tabs > li > a, [role=\"tab\"]');for (var i = 0; i <"
                + " tabs.length; i++) {  var t = tabs[i];  if (!isVisible(t)) continue;  if"
                + " (t.disabled || t.getAttribute('aria-disabled') === 'true') continue;  var key ="
                + " i + ':' + (t.innerText || '').trim();  if (t.classList.contains('active') ||"
                + " t.classList.contains('is-active') ||"
                + " t.classList.contains('ant-tabs-tab-active') ||"
                + " t.getAttribute('aria-selected') === 'true') {    window.__lcVisitedTabs[key] ="
                + " true;    continue;  }  if (!window.__lcVisitedTabs[key]) {   "
                + " window.__lcVisitedTabs[key] = true;    "
                + " if (t.matches('#tab-wrapper.tab-wrapper > span') && document.querySelector('#pageNation'))"
                + "   t.dispatchEvent(new MouseEvent('mouseover', {bubbles: true}));"
                + " else t.click();    return (t.innerText ||"
                + " '').trim() || ('Tab-' + i);  }}return null;";
    private static final String ACTIVE_TAB_JS = """
            const selected = document.querySelector(
              '.tab-wrapper > .active, .el-tabs__item.is-active, .ant-tabs-tab-active, .nav-tabs > li.active > a, [role="tab"][aria-selected="true"]'
            );
            return selected ? selected.textContent.trim().slice(0, 100) : '';
            """;

    public BrowserPool(CrawlConfig cfg, Consumer<String> logger) {
        this(cfg, logger, null);
    }

    public BrowserPool(
            CrawlConfig cfg,
            Consumer<String> logger,
            io.github.xunlian.text.TextDetectionEngine textEngine) {
        this.cfg = cfg;
        this.textEngine = textEngine != null
                ? textEngine
                : new io.github.xunlian.text.TextDetectionEngine(cfg.textDetection);
        this.logger = logger;
        int n = Math.max(1, cfg.browserCount);
        this.idle = new ArrayBlockingQueue<>(n);
    }

    /** 仅导航并等待验证结果，不点击验证码、分页或站外页面中的交互控件。 */
    public BrowserReview review(String url) throws InterruptedException {
        if (closed) return BrowserReview.unavailable("浏览器不可用");
        if (initFailed) return BrowserReview.unavailable("浏览器不可用");
        WebDriver driver = borrow();
        if (driver == null) return BrowserReview.unavailable("Firefox 142 启动失败或已停止");
        boolean[] brokenDriver = {false};
        try {
            boolean external = !contentScope.test(url);
            String httpsUrl = external ? httpsUpgradeUrl(url) : null;
            if (httpsUrl != null) {
                BrowserReview upgraded = reviewAttempt(driver, httpsUrl, true, true, brokenDriver);
                if (upgraded.accessible()) {
                    return new BrowserReview(
                            upgraded.status(),
                            upgraded.finalUrl(),
                            upgraded.title(),
                            upgraded.html(),
                            true,
                            "浏览器通过 HTTPS 自动升级可访问（主文档 HTTP " + upgraded.status() + "，页面已加载）",
                            upgraded.networkRequests(),
                            upgraded.networkIncomplete());
                }
                if (brokenDriver[0]) {
                    release(driver, true);
                    driver = borrow();
                    if (driver == null) return upgraded;
                    brokenDriver[0] = false;
                }
            }
            return reviewAttempt(driver, url, external, false, brokenDriver);
        } finally {
            release(driver, brokenDriver[0]);
        }
    }

    /** 返回站外 HTTP 复核可尝试的 HTTPS 升级地址，供测试注入本地可控端口。 */
    protected String httpsUpgradeUrl(String url) {
        return UrlUtil.httpsUpgradeOf(url);
    }

    private BrowserReview reviewAttempt(
            WebDriver driver, String url, boolean external, boolean httpsUpgradeAttempt, boolean[] brokenDriver)
            throws InterruptedException {
        BrowserNetworkCollector network = networkCollector(driver, url);
        try {
            firefoxNetworks.get(driver).reset(url);
            boolean navigationTimedOut = navigate(driver, url, httpsUpgradeAttempt);
            long deadline = System.currentTimeMillis() + cfg.renderWaitMs;
            int status = -1;
            String finalUrl = driver.getCurrentUrl();
            String title = "";
            do {
                if (closed || Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException("浏览器复核已停止");
                }
                drainNetwork(driver, network);
                finalUrl = driver.getCurrentUrl();
                status = firefoxNetworks.get(driver).status(finalUrl);
                JavascriptExecutor js = (JavascriptExecutor) driver;
                String text = (String) js.executeScript("""
                        if (document.contentType.startsWith('image/')) return null;
                        return document.body ? document.body.innerText : '';
                        """);
                String html = driver.getPageSource();
                title = driver.getTitle();
                boolean ready =
                        Boolean.TRUE.equals(
                                js.executeScript(PAGE_READY_JS));
                boolean quiet = ready && !network.hasPending();
                boolean confirmsPage = BrowserReview.confirmsAccess(status, text, html)
                        && (quiet || (external && text.length() >= 200 && hasLoadedSiteNavigation(js)));
                boolean confirmsImage = quiet && text == null && status >= 200 && status < 300
                        && Boolean.TRUE.equals(js.executeScript("""
                                        const image = document.images[0];
                                        return !!(image && image.complete && image.naturalWidth > 0);
                                        """));
                if (!navigationTimedOut && !BrowserReview.hasErrorTitle(title) && (confirmsPage || confirmsImage)) {
                    drainNetwork(driver, network);
                    return new BrowserReview(
                            status,
                            finalUrl,
                            title,
                            html,
                            true,
                            "浏览器可访问（主文档 HTTP " + status + "，页面已加载）",
                            network.snapshot(),
                            network.failureReason() != null);
                }
                if (httpsUpgradeAttempt && status >= 400 && quiet && AccessChallenge.detect(status, html) == null) {
                    break;
                }
                Thread.sleep(250);
            } while (!navigationTimedOut && System.currentTimeMillis() < deadline);
            drainNetwork(driver, network);
            String html = driver.getPageSource();
            String detail = "浏览器未确认正常访问（主文档状态 " + (status > 0 ? status : "未知") + "，缺少足够的页面就绪或内容证据）";
            if (status >= 400) {
                detail = AccessChallenge.detect(status, html) == null
                        ? "浏览器主文档返回 HTTP " + status
                        : "浏览器仍停留在访问验证页（主文档 HTTP " + status + "）";
            }
            return new BrowserReview(
                    status,
                    finalUrl,
                    title,
                    html,
                    false,
                    (navigationTimedOut ? "页面加载超时，保留可用页面证据；" : "")
                            + detail + "，需人工确认",
                    network.snapshot(),
                    network.failureReason() != null);
        } catch (InterruptedException ex) {
            brokenDriver[0] = true;
            throw ex;
        } catch (Exception ex) {
            if (!httpsUpgradeAttempt) {
                io.github.xunlian.util.AppLog.error("BrowserPool 操作异常", ex);
            }
            brokenDriver[0] = !httpsUpgradeAttempt || safeCurrentUrl(driver) == null;
            drainNetwork(driver, network);
            return new BrowserReview(
                    -1,
                    null,
                    null,
                    null,
                    false,
                    (ex instanceof org.openqa.selenium.TimeoutException ? "浏览器导航超时" : "浏览器复核失败：" + ex.getClass().getSimpleName())
                            + "，需人工确认",
                    network.snapshot(),
                    network.failureReason() != null);
        }
    }

    /** 已加载的站外首页可用可见导航证明访问，无需等待后续 DOM 更新停歇。 */
    private static boolean hasLoadedSiteNavigation(JavascriptExecutor js) {
        return Boolean.TRUE.equals(js.executeScript("""
                if (document.readyState !== 'complete' || performance.now() - (window.__lcReadyAt || 0) < 600) return false;
                const visible = (node) => node.getClientRects().length > 0
                    && getComputedStyle(node).visibility === 'visible';
                if ([...document.querySelectorAll(':modal, [aria-modal="true"]')].some(visible)) return false;
                const destinations = new Set();
                for (const link of document.querySelectorAll('a[href]')) {
                    if (link.origin !== location.origin || !link.innerText.trim() || !visible(link)) continue;
                    const path = link.pathname + link.search;
                    if (path !== location.pathname + location.search) destinations.add(path);
                    if (destinations.size >= 3) return true;
                }
                return false;
                """));
    }

    /**
     * 记录单次浏览器渲染提取的链接、交互次数和完成情况。
     *
     * @author zanghaibin
     */
    public static class RenderResult {
        public final Set<String> links = new LinkedHashSet<>();
        public final List<BrowserNetworkRequest> networkRequests = new ArrayList<>();
        public boolean completed;
        public String failureReason;
        public final io.github.xunlian.model.ContentScan contentScan = new io.github.xunlian.model.ContentScan();
        public final io.github.xunlian.model.TextScan textScan = new io.github.xunlian.model.TextScan();
        public long navigationMs;
        public long initialWaitMs;
        public long interactionMs;
        public long totalMs;
        public int pagesClicked = 0;
        public int tabsSwitched = 0;
    }

    /** 使用无头 Firefox 142 渲染指定 URL，自动切换 Tab 并循环点击“下一页”，边翻页边通过 onLink 回调实时推送发现的链接 */
    public RenderResult renderAndExtract(String url, Consumer<String> onLink)
            throws InterruptedException {
        return renderAndExtract(url, onLink, null);
    }

    /** 异常接口来源页在指定接口完成后提前停止翻页，普通扫描不启用此条件。 */
    public RenderResult renderAndExtract(String url, Consumer<String> onLink,
            java.util.function.Predicate<List<BrowserNetworkRequest>> complete)
            throws InterruptedException {
        RenderResult res = new RenderResult();
        long renderStarted = System.nanoTime();
        long interactionStarted = 0;
        if (closed || initFailed) {
            res.failureReason = closed ? "检测已停止" : initFailure;
            return res;
        }
        WebDriver driver = borrow();
        if (driver == null) {
            res.failureReason = initFailure;
            return res;
        }
        boolean brokenDriver = false;
        BrowserNetworkCollector network = networkCollector(driver, url);
        long[] networkNanos = {0};
        Runnable drain = () -> {
            long started = System.nanoTime();
            try {
                drainNetwork(driver, network);
            } finally {
                networkNanos[0] += System.nanoTime() - started;
            }
        };
        try {
            String startHost = UrlUtil.hostOf(url);
            firefoxNetworks.get(driver).reset(url);
            long navigationStarted = System.nanoTime();
            boolean navigationTimedOut;
            try {
                navigationTimedOut = navigate(driver, url);
            } finally {
                res.navigationMs = elapsedMillis(navigationStarted);
            }
            if (navigationTimedOut) res.failureReason = "页面加载超时，已保留可用 DOM，动态扫描未完成";
            JavascriptExecutor js = (JavascriptExecutor) driver;
            js.executeScript(HOOK_JS);
            long settleStarted = System.nanoTime();
            if (!waitForQuiet(js, cfg.renderWaitMs, drain, network) && res.failureReason == null)
                res.failureReason = "等待 DOM/AJAX 稳定超时，检测结果可能不完整";
            res.initialWaitMs = elapsedMillis(settleStarted);

            // 空 DOM 不等于服务端 0 字节响应；保留导航证据并进行一次延迟重试。
            Object bodyLen =
                    js.executeScript(
                            "return document.body ? document.body.innerHTML.trim().length : 0;");
            if (bodyLen instanceof Number && ((Number) bodyLen).intValue() == 0) {
                String firstEvidence = navigationEvidence(driver, network);
                logger.accept("浏览器 DOM 为空，等待后重试一次: " + url + "；" + firstEvidence);
                Thread.sleep(Math.max(1000, cfg.delayMs));
                if (closed || Thread.currentThread().isInterrupted())
                    throw new InterruptedException("检测已停止");
                driver.navigate().refresh();
                js.executeScript(HOOK_JS);
                if (!waitForQuiet(js, cfg.renderWaitMs, drain, network) && res.failureReason == null)
                    res.failureReason = "等待 DOM/AJAX 稳定超时，检测结果可能不完整";
                bodyLen =
                        js.executeScript(
                                "return document.body ? document.body.innerHTML.trim().length :"
                                        + " 0;");
                if (!(bodyLen instanceof Number) || ((Number) bodyLen).intValue() == 0) {
                    res.failureReason =
                            "重试后浏览器 DOM 仍为空；首次："
                                    + firstEvidence
                                    + "；重试："
                                    + navigationEvidence(driver, network);
                    logger.accept("动态页面无法提取: " + url + "；" + res.failureReason);
                    return res;
                }
                logger.accept("空页面重试恢复，继续提取动态内容: " + url);
            }

            // 采集当前视图并翻完所有分页，然后尝试切换到下一个 Tab 重复
            interactionStarted = System.nanoTime();
            int maxTabs = 15;
            String tabLabel = onLink == null ? "" : (String) js.executeScript(ACTIVE_TAB_JS);
            views:
            for (int tabIdx = 0; tabIdx < maxTabs && !closed; tabIdx++) {
                for (int click = 0; click <= cfg.maxPaginationClicks && !closed; click++) {
                    long roundStarted = System.nanoTime();
                    long networkBeforeRound = networkNanos[0];
                    drain.run();
                    long captureStarted = System.nanoTime();
                    boolean inspectContent = (cfg.checkSensitiveContent || cfg.textDetection.enabled())
                            && contentScope.test(driver.getCurrentUrl());
                    Object source = inspectContent || cfg.checkResources
                            ? js.executeScript("return document.documentElement.outerHTML;") : null;
                    long snapshotMs = elapsedMillis(captureStarted);
                    long sensitiveMs = 0;
                    long textMs = 0;
                    if (inspectContent) {
                        if (source != null) {
                            String stage = "动态 DOM：栏目" + (tabIdx + 1) + "，翻页" + click;
                            long sensitiveStarted = System.nanoTime();
                            if (cfg.checkSensitiveContent) res.contentScan.inspect(source.toString(), stage);
                            sensitiveMs = elapsedMillis(sensitiveStarted);
                            long textStarted = System.nanoTime();
                            if (cfg.textDetection.enabled()) {
                                var prepared = textEngine.prepare(source.toString(), url, stage, false);
                                if (textSinks.get() != null) textSinks.get().accept(prepared);
                                else res.textScan.merge(textEngine.inspect(prepared));
                            }
                            textMs = elapsedMillis(textStarted);
                        }
                    }
                    long linksStarted = System.nanoTime();
                    if (onLink != null) {
                        String label = tabLabel.isBlank() ? "" : "「" + tabLabel + "」";
                        linkLocation.set("栏目 " + (tabIdx + 1) + label + "，第 " + (click + 1) + " 页"
                                + (click == 0 ? "" : "（在该栏目翻页 " + click + " 次后发现）"));
                    }
                    try {
                        collectCurrentDomLinks(js, source, res.links, onLink);
                    } finally {
                        linkLocation.remove();
                    }
                    long linksMs = elapsedMillis(linksStarted);
                    long captureMs = elapsedMillis(captureStarted);
                    if (complete != null && complete.test(network.snapshot())) {
                        logger.accept("所选异常接口已完成复查，停止来源页后续翻页：" + url);
                        break views;
                    }

                    if (click > 0 && click % 5 == 0) {
                        logger.accept(
                                String.format(
                                        "正在翻页 %s : Tab#%d 第 %d 页，已发现链接 %d 个",
                                        url, tabIdx + 1, click + 1, res.links.size()));
                    }

                    if (Boolean.TRUE.equals(js.executeScript(VISIBLE_CAPTCHA_JS))) {
                        res.failureReason = "页面要求输入验证码，列表未自动展开，需人工核验";
                        break views;
                    }
                    if (click == cfg.maxPaginationClicks) {
                        break;
                    }
                    // 没有可点击的翻页控件时直接结束，不为详情页空等。
                    long locateStarted = System.nanoTime();
                    Object control = js.executeScript(CLICK_NEXT_JS, "locate");
                    long locateMs = elapsedMillis(locateStarted);
                    if (!(control instanceof org.openqa.selenium.WebElement)) break;
                    // 真实翻页继续保留间隔，避免高频请求触发频率限制。
                    int pause = Math.max(500, cfg.delayMs);
                    Thread.sleep(pause);

                    long clickStarted = System.nanoTime();
                    String prevSig = contentSignature(js);
                    Object clicked;
                    try {
                        clicked = js.executeScript(CLICK_NEXT_JS, "click", control);
                    } catch (org.openqa.selenium.StaleElementReferenceException ex) {
                        clicked = js.executeScript(CLICK_NEXT_JS);
                    }
                    long clickMs = elapsedMillis(clickStarted);
                    if (!Boolean.TRUE.equals(clicked)) {
                        break;
                    }
                    // 等待新页内容加载
                    long waitStarted = System.nanoTime();
                    long networkBeforeWait = networkNanos[0];
                    if (!waitForChangeOrQuiet(js, prevSig, cfg.renderWaitMs, drain, network)
                            && res.failureReason == null)
                        res.failureReason = "翻页后等待 DOM/AJAX 稳定超时，检测结果可能不完整";
                    String currentSig = contentSignature(js);
                    String curUrl = safeCurrentUrl(driver);
                    long waitMs = TimeUnit.NANOSECONDS.toMillis(
                            System.nanoTime() - waitStarted - (networkNanos[0] - networkBeforeWait));
                    long totalMs = elapsedMillis(roundStarted);
                    if (totalMs >= 2000 || (click + 1) % 5 == 0) {
                        long networkMs = TimeUnit.NANOSECONDS.toMillis(networkNanos[0] - networkBeforeRound);
                        logger.accept(String.format(
                                "翻页耗时：栏目 %d，第 %d→%d 页，网络事件与正文 %dms，DOM 采集与内容检测 %dms"
                                        + "（HTML 快照 %dms，敏感内容 %dms，文本校对准备与提交 %dms，链接与资源 %dms），"
                                        + "查找按钮 %dms，签名与点击 %dms，等待与检查 %dms，限速间隔 %dms，总计 %dms；%s",
                                tabIdx + 1, click + 1, click + 2, networkMs, captureMs,
                                snapshotMs, sensitiveMs, textMs, linksMs,
                                locateMs, clickMs, waitMs, pause, totalMs, url));
                    }
                    if (currentSig.isEmpty() || prevSig.equals(currentSig)) {
                        res.failureReason = "点击下一页后未确认列表内容变化，分页检测未完成";
                        if (Boolean.TRUE.equals(js.executeScript(VISIBLE_CAPTCHA_JS))) continue;
                        logger.accept("翻页 / 加载更多后未发现内容变化，停止当前栏目: " + url);
                        break;
                    }
                    if (curUrl != null) {
                        if (!UrlUtil.sameSite(UrlUtil.hostOf(curUrl), startHost)) {
                            break;
                        }
                        if (curUrl.endsWith("/error.html")) {
                            res.failureReason = "翻页跳转到 /error.html，动态扫描未完成";
                            logger.accept("警告: 翻页过程中跳转到 /error.html（可能触发网站频率限制），停止当前页继续翻页: " + url);
                            break;
                        }
                    }
                    res.pagesClicked++;
                }
                // 尝试点击同页面的其他栏目 Tab（如“邳州新闻 / 省内动态 / 国内要闻”）
                Object tabName = js.executeScript(CLICK_NEXT_TAB_JS);
                if (tabName == null) {
                    break;
                }
                res.tabsSwitched++;
                tabLabel = tabName.toString();
                logger.accept("切换栏目 Tab [" + tabName + "] : " + url);
                Thread.sleep(Math.max(500, cfg.delayMs));
                if (!waitForQuiet(js, cfg.renderWaitMs, drain, network) && res.failureReason == null)
                    res.failureReason = "等待 DOM/AJAX 稳定超时，检测结果可能不完整";
            }
            res.completed = !closed && res.failureReason == null;
        } catch (Exception e) {
                io.github.xunlian.util.AppLog.error("BrowserPool 操作异常", e);
            res.failureReason = e.getClass().getSimpleName() + ": " + e.getMessage();
            brokenDriver = true;
            logger.accept("浏览器渲染异常 " + url + " : " + e.getMessage());
        } finally {
            drain.run();
            res.networkRequests.addAll(network.snapshot());
            if (network.failureReason() != null) {
                res.completed = false;
                res.failureReason =
                        res.failureReason == null
                                ? network.failureReason()
                                : res.failureReason + "；" + network.failureReason();
            }
            release(driver, brokenDriver);
            if (interactionStarted != 0) res.interactionMs = elapsedMillis(interactionStarted);
            res.totalMs = elapsedMillis(renderStarted);
            logger.accept("浏览器耗时：导航 " + res.navigationMs + "ms，首次稳定等待 "
                    + res.initialWaitMs + "ms，总计 " + res.totalMs + "ms；" + url);
        }
        return res;
    }

    @SuppressWarnings("unchecked")
    private void collectCurrentDomLinks(
            JavascriptExecutor js, Object html, Set<String> out, Consumer<String> onLink) {
        Object raw = js.executeScript(EXTRACT_LINKS_JS, cfg.checkResources);
        if (cfg.checkResources) {
            Object base = js.executeScript("return document.baseURI;");
            if (html != null && base != null) {
                var doc = org.jsoup.Jsoup.parse(html.toString(), base.toString());
                Set<String> cssLinks = new LinkedHashSet<>();
                for (var style : doc.select("style"))
                    cssLinks.addAll(
                            CssLinkExtractor.extract(
                                    style.data(), base.toString()));
                for (var element : doc.select("[style]"))
                    cssLinks.addAll(
                            CssLinkExtractor.extract(
                                    element.attr("style"), base.toString()));
                for (String link : cssLinks)
                    if (out.add(link) && onLink != null) onLink.accept(link);
            }
        }
        if (raw instanceof List) {
            for (Object item : (List<Object>) raw) {
                if (item != null) {
                    String norm = UrlUtil.normalize(item.toString());
                    if (norm != null && out.add(norm) && onLink != null) {
                        onLink.accept(norm);
                    }
                }
            }
        }
    }

    private static String contentSignature(JavascriptExecutor js) {
        try {
            Object v = js.executeScript(PAGINATION_SIGNATURE_JS);
            return v == null ? "" : v.toString();
        } catch (Exception e) {
                io.github.xunlian.util.AppLog.error("BrowserPool 操作异常", e);
            return "";
        }
    }

    /** Firefox 网络事件不重放请求；尚未提供接口响应正文时明确标记不可用。 */
    private BrowserNetworkCollector networkCollector(WebDriver driver, String page) {
        return new BrowserNetworkCollector(page, cfg.checkSensitiveContent ? (id, request) -> {
            if (!contentScope.test(request.url())) return null;
            var result = new io.github.xunlian.model.ContentScan();
            String mime = request.mimeType() == null ? "" : request.mimeType().toLowerCase(java.util.Locale.ROOT);
            if (!(mime.startsWith("text/") || mime.contains("json") || mime.contains("xml") || mime.contains("javascript"))) {
                result.unavailableReason = "非文本接口响应或类型未知";
                return result;
            }
            try {
                Object raw = ((JavascriptExecutor) driver).executeScript(
                        "var key=arguments[0]+' '+arguments[1], a=window.__lcBodies||[];"
                        + "if(a.filter(x=>x.key===key).length!==1)return null;"
                        + "var i=a.findIndex(x=>x.key===key);return i<0?null:a.splice(i,1)[0];",
                        request.method().toUpperCase(java.util.Locale.ROOT), request.url());
                if (raw instanceof Map<?, ?> body) {
                    result.inspect(String.valueOf(body.get("body")), "浏览器 " + request.type() + " 响应正文");
                    result.partial = Boolean.TRUE.equals(body.get("partial"));
                } else result.unavailableReason = "接口响应正文不可用、并发响应无法唯一关联或达到采集预算";
            } catch (RuntimeException ex) { result.unavailableReason = "接口响应正文读取失败"; }
            return result;
        } : null);
    }

    private void drainNetwork(WebDriver driver, BrowserNetworkCollector network) {
        FirefoxNetwork source = firefoxNetworks.get(driver);
        if (source == null) network.markUnavailable();
        else {
            try { source.drain(network); }
            catch (RuntimeException ex) { network.markUnavailable(); }
        }
    }

    private String navigationEvidence(WebDriver driver, BrowserNetworkCollector network) {
        drainNetwork(driver, network);
        return "最终地址=" + safeCurrentUrl(driver) + "；" + network.documentEvidence();
    }

    /** 只提取文档响应和网络错误，不将 Cookie、认证头等信息写入日志。 */
    static String documentEventEvidence(String raw) {
        Map<?, ?> outer = new Json().toType(raw, Map.class);
        if (!(outer.get("message") instanceof Map<?, ?> message)
                || !(message.get("params") instanceof Map<?, ?> params)
                || !"Document".equals(params.get("type"))) return null;
        if ("Network.loadingFailed".equals(message.get("method"))) {
            return "网络错误="
                    + params.get("errorText")
                    + (params.get("blockedReason") == null
                            ? ""
                            : "；阻止原因=" + params.get("blockedReason"));
        }
        if ("Network.responseReceived".equals(message.get("method"))
                && params.get("response") instanceof Map<?, ?> response) {
            return "文档 HTTP="
                    + response.get("status")
                    + "；地址="
                    + response.get("url")
                    + "；类型="
                    + response.get("mimeType");
        }
        return null;
    }

    private boolean waitForQuiet(JavascriptExecutor js, int maxWaitMs, Runnable drain,
            BrowserNetworkCollector network) throws InterruptedException {
        long deadline = System.currentTimeMillis() + maxWaitMs;
        do {
            if (closed || Thread.currentThread().isInterrupted()) throw new InterruptedException("检测已停止");
            drain.run();
            if (Boolean.TRUE.equals(js.executeScript(PAGE_READY_JS)) && !network.hasPending()) return true;
            Thread.sleep(100);
        } while (System.currentTimeMillis() < deadline);
        drain.run();
        return false;
    }

    private boolean waitForChangeOrQuiet(JavascriptExecutor js, String prevSig, int maxWaitMs,
            Runnable drain, BrowserNetworkCollector network) throws InterruptedException {
        long deadline = System.currentTimeMillis() + maxWaitMs;
        do {
            if (closed || Thread.currentThread().isInterrupted()) throw new InterruptedException("检测已停止");
            drain.run();
            String signature = contentSignature(js);
            if (!signature.isEmpty() && !signature.equals(prevSig))
                return waitForQuiet(js, maxWaitMs, drain, network);
            Thread.sleep(100);
        } while (System.currentTimeMillis() < deadline);
        return false;
    }

    private static long elapsedMillis(long started) {
        return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    /** 导航超时不等同于会话损坏；停止加载后仅在目标页面 DOM 仍可读取时保留实例。 */
    private boolean navigate(WebDriver driver, String url) {
        return navigate(driver, url, false);
    }

    private boolean navigate(WebDriver driver, String url, boolean httpsUpgradeAttempt) {
        String previous = safeCurrentUrl(driver);
        try {
            Duration timeout = httpsUpgradeAttempt
                    ? Duration.ofMillis(Math.min(15000, Math.max(5000, cfg.timeoutMs)))
                    : Duration.ofMillis(Math.max(15000, cfg.timeoutMs * 2L));
            driver.manage().timeouts().pageLoadTimeout(timeout);
            driver.get(url);
            return false;
        } catch (org.openqa.selenium.TimeoutException ex) {
            try {
                ((JavascriptExecutor) driver).executeScript("window.stop();");
                String current = driver.getCurrentUrl();
                boolean navigated = java.util.Objects.equals(UrlUtil.normalize(current), UrlUtil.normalize(url))
                        || !java.util.Objects.equals(current, previous);
                if (!navigated || current == null || !current.startsWith("http")) throw ex;
                Object usable = ((JavascriptExecutor) driver).executeScript(
                        "return !!(document.body && document.body.innerHTML.trim().length > 0);");
                if (!Boolean.TRUE.equals(usable)) throw ex;
                logger.accept("页面导航超时，已停止加载并保留可用 DOM 和浏览器实例；本页标记未完成：" + url);
                return true;
            } catch (RuntimeException recoveryFailure) {
                throw ex;
            }
        }
    }

    private static String safeCurrentUrl(WebDriver d) {
        try {
            return d.getCurrentUrl();
        } catch (Exception e) {
                io.github.xunlian.util.AppLog.error("BrowserPool 操作异常", e);
            return null;
        }
    }

    private synchronized WebDriver borrow() throws InterruptedException {
        WebDriver d = idle.poll();
        if (d != null) {
            return d;
        }
        if (all.size() < Math.max(1, cfg.browserCount)) {
            try {
                WebDriver created = createDriver();
                all.add(created);
                return created;
            } catch (Throwable t) {
                io.github.xunlian.util.AppLog.error("BrowserPool 操作异常", t);
                initFailure = "启动 Firefox 142 失败: " + t.getMessage();
                initFailed = all.isEmpty();
                logger.accept("启动 Firefox 142 失败（后续页面将仅使用静态解析）: " + t.getMessage());
                return null;
            }
        }
        return idle.take();
    }

    private void release(WebDriver d, boolean broken) {
        if (d == null) {
            return;
        }
        if (closed || broken) {
            firefoxNetworks.remove(d);
            all.remove(d);
            quietQuit(d);
            return;
        }
        if (!idle.offer(d)) {
            firefoxNetworks.remove(d);
            all.remove(d);
            quietQuit(d);
        }
    }

    private WebDriver createDriver() {
        File binary = BrowserRuntime.runtimeFile("xunlian.firefox", "browser/firefox142/core/firefox.exe");
        File gecko = BrowserRuntime.runtimeFile("xunlian.geckodriver", "browser/geckodriver.exe");
        if (cfg.firefoxPath != null && !cfg.firefoxPath.isBlank()) binary = new File(cfg.firefoxPath);
        if (cfg.geckoDriverPath != null && !cfg.geckoDriverPath.isBlank()) gecko = new File(cfg.geckoDriverPath);
        if (!binary.isFile() || !gecko.isFile()) throw new IllegalStateException("请配置独立 Firefox 142.0 和 GeckoDriver 路径");
        FirefoxOptions opts = new FirefoxOptions();
        opts.setBinary(binary.getAbsolutePath());
        if (!cfg.showBrowser) opts.addArguments("-headless");
        opts.addPreference("network.proxy.type", 0);
        opts.addPreference("dom.security.https_only_mode", false);
        opts.addPreference("dom.security.https_first", false);
        opts.setAcceptInsecureCerts(cfg.insecure);
        opts.setPageLoadStrategy(org.openqa.selenium.PageLoadStrategy.EAGER);
        opts.setCapability("webSocketUrl", true);
        FirefoxDriver driver = new FirefoxDriver(new GeckoDriverService.Builder()
                .usingDriverExecutable(gecko).build(), opts);
        try {
            String version = driver.getCapabilities().getBrowserVersion();
            if (!(version.equals("142.0") || version.startsWith("142.0.")))
                throw new IllegalStateException("要求 Firefox 142.0，实际为 " + version);
            driver.manage().window().maximize();
            driver.manage().timeouts().pageLoadTimeout(Duration.ofSeconds(40));
            driver.manage().timeouts().scriptTimeout(Duration.ofSeconds(15));
            firefoxNetworks.put(driver, new FirefoxNetwork(driver, HOOK_JS));
            logger.accept("已启动 Firefox 142 浏览器实例 (" + (all.size() + 1) + "/" + cfg.browserCount + ")");
            return driver;
        } catch (RuntimeException ex) { quietQuit(driver); throw ex; }
    }

    @Override
    public void close() {
        closed = true;
        firefoxNetworks.clear();
        idle.clear();
        List<WebDriver> copy;
        synchronized (all) {
            copy = new ArrayList<>(all);
            all.clear();
        }
        for (WebDriver d : copy) {
            quietQuit(d);
        }
    }

    private static void quietQuit(WebDriver d) {
        try {
            d.quit();
        } catch (Throwable ignored) {
        }
    }
}
