package io.github.xunlian.crawler;

import io.github.xunlian.browser.BrowserNetworkRequest;
import io.github.xunlian.browser.BrowserPool;
import io.github.xunlian.browser.BrowserReview;
import io.github.xunlian.browser.DynamicDetector;
import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.http.HttpFetcher;
import io.github.xunlian.http.StartProtocolResolver;
import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.util.UrlUtil;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 多线程爬虫：站内页面 GET 并解析链接（动态页面交给 Firefox 142 渲染并自动翻页）， 站外链接只检查可访问性。所有 URL 规范化后去重，每个地址只检查一次。
 *
 * @author zanghaibin
 */
public class Crawler {

    /**
     * 接收链接检查结果、运行日志和检测结束事件。
     *
     * @author zanghaibin
     */
    public interface Listener {
        /** 每次检查完一个链接时回调（含正常、警告、失效） */
        default void onChecked(LinkRecord rec) {}

        /** 发现失效或警告链接（工作线程中回调） */
        void onIssue(LinkRecord rec);

        void onLog(String msg);

        /** 链接及浏览器扫描完成，文本校对可能仍在后台执行。 */
        default void onLinksFinished() {}

        /** 结束（正常完成或被停止） */
        void onFinished(boolean stopped);
    }

    /**
     * 保存某个站点的检测统计快照，供界面和报告使用。
     *
     * @author zanghaibin
     */
    public static class Summary {
        public String site;
        public String startUrl;
        public String ownerEmail;
        public String protocolSelection;
        public String recheckSourceId;
        public int recheckTargets;
        public int recheckRecovered;
        public int recheckRemaining;
        public int recheckUnverified;
        public long startTime;
        public long durationMs;
        public int discovered;
        public int checked;
        public int excluded;
        public CrawlConfig config;
        public int pagesParsed;
        public int renderedPages;
        public int renderRequested;
        public java.util.Map<String, String> renderFailures = java.util.Map.of();
        public java.util.Map<String, String> renderResults = java.util.Map.of();
        public int pending;
        public int httpQueued;
        public int retryQueued;
        public int retries;
        public boolean timingAvailable;
        public long httpMs, retryWaitMs, browserMs, navigationMs, initialWaitMs, interactionMs, textMs;
        public int textActive, textQueued;
        public int textCompleted, textFailed;
        public long lastTextCompletedAt;
        public boolean linksFinished;
        public java.util.Map<String, Long> slowPages = java.util.Map.of();
        public int httpActive;
        public int browserQueued;
        public int browserActive;
        public int broken;
        public int warn;
        public boolean paused;
        public boolean stopped;
        public boolean finished;
    }

    /**
     * 保存站点的任务边界及原始配置，未完成浏览器页面在恢复时重新访问。
     *
     * @author zanghaibin
     */
    public static final class Checkpoint {
        public int savedRecordCount;
        public CrawlConfig config;
        public Summary summary;
        public java.util.Map<String, LinkRecord> records = new java.util.LinkedHashMap<>();
        public java.util.Map<String, LinkRecord> excluded = new java.util.LinkedHashMap<>();
        public java.util.Map<String, HttpJob> httpJobs = new java.util.LinkedHashMap<>();
        public Set<String> browserUrls = new LinkedHashSet<>();
        public Set<String> textUrls = new LinkedHashSet<>();
        public Set<String> parsedUrls = new LinkedHashSet<>();
        public Set<String> renderedUrls = new LinkedHashSet<>();
        public java.util.Map<String, Long> slowPages = new java.util.LinkedHashMap<>();
        public String rootHost;
        public String contentSalt;
        public List<LinkRecord> recheckTargets;
        public Set<String> recheckFailures;
        public String recheckSourceId;
    }

    /**
     * 描述可重新入队的 HTTP 工作，不保存请求体、认证头或响应正文。
     *
     * @author zanghaibin
     */
    public static final class HttpJob {
        public String url;
        public int depth;
        public int attempt;
        public long readyAt;
        public HttpJob() {}
        HttpJob(String url, int depth, int attempt, long delay) {
            this.url = url; this.depth = depth; this.attempt = attempt;
            this.readyAt = System.currentTimeMillis() + delay;
        }
    }

    private static final com.google.gson.Gson CHECKPOINT_JSON = new com.google.gson.GsonBuilder()
            .registerTypeAdapter(new com.google.gson.reflect.TypeToken<Set<String>>() {}.getType(),
                    (com.google.gson.InstanceCreator<Set<String>>) type -> ConcurrentHashMap.newKeySet())
            .excludeFieldsWithModifiers(java.lang.reflect.Modifier.STATIC, java.lang.reflect.Modifier.PRIVATE).create();
    private final AtomicBoolean started = new AtomicBoolean();
    private final Object checkpointGate = new Object();
    private final java.util.Map<String, HttpJob> unfinishedHttp = new java.util.LinkedHashMap<>();
    private final Set<String> unfinishedBrowser = new LinkedHashSet<>();
    private final java.util.Map<String, Integer> unfinishedText = new java.util.LinkedHashMap<>();
    private final Set<String> parsedUrls = ConcurrentHashMap.newKeySet();
    private final Set<String> renderedUrls = ConcurrentHashMap.newKeySet();
    private final AtomicInteger activeWork = new AtomicInteger();
    private final AtomicInteger activeBrowserWork = new AtomicInteger();
    private final AtomicInteger activeTextWork = new AtomicInteger();
    private volatile boolean paused;
    private Checkpoint restored;
    private long previousDurationMs;
    private long segmentStarted;

    public void pause() {
        synchronized (checkpointGate) { paused = true; }
        if (textPool != null) textPool.pause();
        listener.onLog("已请求暂停，正在处理的页面会先收尾；尚未执行的任务保留。");
    }
    public void resume() {
        synchronized (checkpointGate) { paused = false; checkpointGate.notifyAll(); }
        if (textPool != null) textPool.resume();
        listener.onLog("继续扫描。");
    }
    public boolean isPaused() { return paused; }
    public boolean isQuiescent() { return paused && activeWork.get() == 0 && (textPool == null || textPool.isIdle()); }
    private boolean enterWork() throws InterruptedException {
        synchronized (checkpointGate) {
            while (paused && !stopped) checkpointGate.wait();
            if (stopped) return false;
            activeWork.incrementAndGet(); return true;
        }
    }
    private void leaveWork() { activeWork.decrementAndGet(); }

    /** 为批次中尚未开始的站点生成明确的中间结果，不认定其已完成。 */
    public static Summary pendingSummary(CrawlConfig config, boolean paused, boolean stopped) {
        Summary summary = new Summary(); summary.startUrl = config.startUrl;
        summary.site = UrlUtil.siteLabel(config.startUrl); summary.config = config.copyForSite(config.startUrl);
        summary.ownerEmail = config.ownerEmail; summary.pending = 1;
        summary.paused = paused; summary.stopped = stopped;
        return summary;
    }

    /** 获取独立的可持久化快照，保留任务边界以便重做未完成页面。 */
    public Checkpoint checkpoint() {
        Checkpoint point = checkpointForStorage();
        point.records.replaceAll((key, record) -> copyRecord(record));
        point.excluded.replaceAll((key, record) -> copyRecord(record));
        return point;
    }

    /** 捕获断点的任务边界及记录引用，由存储层逐条锁定并序列化。 */
    public Checkpoint checkpointForStorage() {
        Checkpoint point = new Checkpoint();
        synchronized (checkpointGate) {
            point.config = cfg.copyForSite(cfg.startUrl);
            point.summary = summary(); point.rootHost = rootHost;
            point.contentSalt = io.github.xunlian.model.ContentScan.checkpointSalt();
            point.httpJobs.putAll(unfinishedHttp); point.browserUrls.addAll(unfinishedBrowser);
            point.textUrls.addAll(unfinishedText.keySet());
            point.parsedUrls.addAll(parsedUrls); point.renderedUrls.addAll(renderedUrls);
            point.slowPages.putAll(slowPages);
            point.records.putAll(records);
            point.excluded.putAll(excludedRecords);
            if (recheck != null) {
                point.recheckTargets = recheck.targets; point.recheckFailures = recheck.failedPages;
                point.recheckSourceId = recheck.sourceId;
            }
        }
        return point;
    }

    private static LinkRecord copyRecord(LinkRecord record) {
        return CHECKPOINT_JSON.fromJson(serializeCheckpointRecord(record), LinkRecord.class);
    }

    /** 在扫描证据锁内生成单条持久化记录。 */
    public static String serializeCheckpointRecord(LinkRecord record) {
        synchronized (record) {
            var scan = record.contentScan;
            var text = record.textScan;
            synchronized (scan == null ? record : scan) {
                synchronized (text == null ? record : text) {
                    return CHECKPOINT_JSON.toJson(record);
                }
            }
        }
    }

    /** 按原配置恢复站点；已完成站点只恢复结果，不再发请求。 */
    public static Crawler restore(Checkpoint point, Listener listener) {
        Crawler crawler = new Crawler(point.config, listener);
        crawler.restoreFrom(point); return crawler;
    }
    void restoreFrom(Checkpoint point) {
        if (point.config == null) throw new IllegalArgumentException("断点缺少原始配置");
        restored = point;
        if (point.contentSalt != null) io.github.xunlian.model.ContentScan.restoreCheckpointSalt(point.contentSalt);
        point.records.forEach((key, record) -> records.put(key, copyRecord(record)));
        point.excluded.forEach((key, record) -> excludedRecords.put(key, copyRecord(record)));
        records.values().forEach(LinkRecord::claim);
        if (point.recheckTargets != null) recheck = RecheckPlan.restoreSite(point.config,
                point.recheckTargets, point.recheckFailures, point.recheckSourceId);
        rootHost = point.rootHost == null ? rootHost : point.rootHost;
        if (point.summary == null) return;
        Summary old = point.summary;
        if (old.site != null) siteName = old.site;
        effectiveStartUrl = old.startUrl; protocolSelection = old.protocolSelection;
        startTime = old.startTime; previousDurationMs = old.durationMs;
        parsedUrls.addAll(point.parsedUrls); pagesParsed.set(parsedUrls.size());
        renderedUrls.addAll(point.renderedUrls);
        renderResults.putAll(old.renderResults); renderFailures.putAll(old.renderFailures);
        slowPages.putAll(point.slowPages);
        httpMs.add(old.httpMs); retryMs.add(old.retryWaitMs); browserMs.add(old.browserMs);
        textMs.add(old.textMs);
        textCompleted.set(old.textCompleted); textFailed.set(old.textFailed);
        lastTextCompletedAt = old.lastTextCompletedAt;
        navigationMs.add(old.navigationMs); stableMs.add(old.initialWaitMs); interactionMs.add(old.interactionMs);
        retries.set(old.retries);
        if (!old.finished) {
            Set<String> redo = new LinkedHashSet<>(point.httpJobs.keySet()); redo.addAll(point.browserUrls); redo.addAll(point.textUrls);
            records.values().stream().filter(r -> !r.browserNetwork && r.level == LinkRecord.Level.PENDING)
                    .forEach(r -> redo.add(r.url));
            for (LinkRecord r : records.values()) if (redo.contains(r.url) && !r.browserNetwork) {
                r.level = LinkRecord.Level.PENDING; r.status = -1; r.error = null; r.contentScan = null; r.textScan = null;
                r.browserStatus = -1; r.browserResult = null; r.dynamicState = "等待断点恢复";
                renderedUrls.remove(r.url); renderResults.remove(r.url); renderFailures.remove(r.url);
            }
        } else { finished.set(true); linksFinished.set(old.linksFinished || !old.stopped); stopped = old.stopped; }
        renderedPages.set(renderedUrls.size()); renderRequested.set(renderResults.size());
        for (LinkRecord r : records.values()) {
            r.level = r.linkLevel();
            if (r.level != LinkRecord.Level.PENDING && r.level != LinkRecord.Level.SKIPPED) checked.incrementAndGet();
            if (r.level == LinkRecord.Level.BROKEN) { broken.incrementAndGet(); issues.add(r); }
            else if (r.level == LinkRecord.Level.WARN) { warn.incrementAndGet(); issues.add(r); }
            else if (r.hasTextFindings() || r.contentScan != null && r.contentScan.hasFindings()) issues.add(r);
        }
    }

    /** 匹配内联脚本中通过 document.write 等拼接的 href/src 链接 */
    private static final Pattern SCRIPT_HREF_PATTERN =
            Pattern.compile("(?i)(?:href|src)\\s*=\\s*(\\\\?[\"'])([^\"'<>\\\\\\s]+)\\1(?!\\s*\\+)");

    private final CrawlConfig cfg;
    private final io.github.xunlian.text.TextDetectionEngine textEngine;
    private RecheckPlan.SitePlan recheck;
    private final Listener listener;
    private final HttpFetcher fetcher;
    private final BrowserPool browserPool;
    private final List<Pattern> excludeRegex = new ArrayList<>();
    private final List<String> excludeText = new ArrayList<>();
    private String siteName;
    private final String siteDirectory;
    private volatile String rootHost;
    private volatile String effectiveStartUrl;
    private volatile String protocolSelection;

    private final ConcurrentHashMap<String, LinkRecord> records = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, LinkRecord> excludedRecords = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<LinkRecord> issues = new ConcurrentLinkedQueue<>();
    private ThreadPoolExecutor pool;
    private ThreadPoolExecutor renderPool;
    private io.github.xunlian.text.TextWorkQueue textPool;
    private java.util.concurrent.ScheduledThreadPoolExecutor retryTimer;
    private final java.util.concurrent.atomic.LongAdder httpMs = new java.util.concurrent.atomic.LongAdder();
    private final java.util.concurrent.atomic.LongAdder retryMs = new java.util.concurrent.atomic.LongAdder();
    private final java.util.concurrent.atomic.LongAdder browserMs = new java.util.concurrent.atomic.LongAdder();
    private final java.util.concurrent.atomic.LongAdder navigationMs = new java.util.concurrent.atomic.LongAdder();
    private final java.util.concurrent.atomic.LongAdder stableMs = new java.util.concurrent.atomic.LongAdder();
    private final java.util.concurrent.atomic.LongAdder interactionMs = new java.util.concurrent.atomic.LongAdder();
    private final java.util.concurrent.atomic.LongAdder textMs = new java.util.concurrent.atomic.LongAdder();
    private final AtomicInteger retries = new AtomicInteger();
    private final ConcurrentHashMap<String, Long> slowPages = new ConcurrentHashMap<>();

    /**
     * 表示可在浏览器工作线程中执行并抛出异常的任务。
     *
     * @author zanghaibin
     */
    @FunctionalInterface
    private interface BrowserTask {
        void run() throws Exception;
    }

    private final AtomicInteger pending = new AtomicInteger();
    private final AtomicInteger textPending = new AtomicInteger();
    private final AtomicInteger textCompleted = new AtomicInteger();
    private final AtomicInteger textFailed = new AtomicInteger();
    private volatile long lastTextCompletedAt;
    private final AtomicBoolean linksFinished = new AtomicBoolean();
    private final AtomicBoolean linksFinishing = new AtomicBoolean();
    private volatile boolean linksNotified;
    private final AtomicInteger checked = new AtomicInteger();
    private final AtomicInteger pagesParsed = new AtomicInteger();
    private final AtomicInteger renderedPages = new AtomicInteger();
    private final AtomicInteger renderRequested = new AtomicInteger();
    private final ConcurrentHashMap<String, String> renderFailures = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> renderResults = new ConcurrentHashMap<>();
    private final AtomicInteger broken = new AtomicInteger();
    private final AtomicInteger warn = new AtomicInteger();
    private final AtomicBoolean finished = new AtomicBoolean();
    private final AtomicBoolean pageLimitLogged = new AtomicBoolean();
    private volatile boolean stopped;
    private volatile long startTime;
    private volatile long endTime;

    public Crawler(CrawlConfig cfg, Listener listener) {
        this(cfg, listener, new HttpFetcher(cfg.timeoutMs, cfg.insecure), null, true);
    }

    public Crawler(CrawlConfig cfg, Listener listener, RecheckPlan.SitePlan recheck) {
        this(cfg, listener);
        this.recheck = recheck;
    }

    Crawler(CrawlConfig cfg, Listener listener, HttpFetcher fetcher, BrowserPool browserPool,
            RecheckPlan.SitePlan recheck) {
        this(cfg, listener, fetcher, browserPool, false);
        this.recheck = recheck;
    }

    Crawler(CrawlConfig cfg, Listener listener, HttpFetcher fetcher, BrowserPool browserPool) {
        this(cfg, listener, fetcher, browserPool, false);
    }

    private Crawler(
            CrawlConfig cfg,
            Listener listener,
            HttpFetcher fetcher,
            BrowserPool browserPool,
            boolean createBrowserIfEnabled) {
        this.cfg = cfg.copyForSite(cfg.startUrl);
        this.textEngine = new io.github.xunlian.text.TextDetectionEngine(this.cfg.textDetection);
        this.listener = listener;
        this.fetcher = fetcher;
        this.browserPool = browserPool != null
                ? browserPool
                : (createBrowserIfEnabled && this.cfg.renderMode != CrawlConfig.RenderMode.OFF
                        ? new BrowserPool(this.cfg, listener::onLog, this.textEngine)
                        : null);
        if (this.browserPool != null) {
            this.browserPool.useTextDetectionEngine(textEngine);
            this.browserPool.useContentScope(this::isInternal);
        }
        this.effectiveStartUrl = this.cfg.startUrl;
        this.rootHost = UrlUtil.hostOf(this.cfg.startUrl);
        this.siteName = UrlUtil.siteLabel(this.cfg.startUrl);
        this.siteDirectory = UrlUtil.siteDirectory(this.cfg.startUrl);
        if (cfg.excludes != null) {
            for (String line : cfg.excludes.split("\\r?\\n")) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                if (line.startsWith("regex:")) {
                    excludeRegex.add(Pattern.compile(line.substring(6).trim()));
                } else {
                    excludeText.add(line);
                }
            }
        }
    }

    /** 启动请求和浏览器工作队列，开始检测当前站点。 */
    public void start() {
        if (finished.get()) return;
        if (!started.compareAndSet(false, true)) throw new IllegalStateException("站点扫描已经启动");
        if (startTime == 0) startTime = System.currentTimeMillis();
        segmentStarted = System.currentTimeMillis();
        if (cfg.textDetection.enabled()) {
            textPool = new io.github.xunlian.text.TextWorkQueue();
            if (paused) textPool.pause();
        }
        retryTimer = new java.util.concurrent.ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "retry-timer");
            thread.setDaemon(true);
            return thread;
        });
        retryTimer.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        AtomicInteger seq = new AtomicInteger();
        pool =
                new ThreadPoolExecutor(
                        cfg.threads,
                        cfg.threads,
                        60,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<>(),
                        r -> {
                            Thread t = new Thread(r, "crawler-" + seq.incrementAndGet());
                            t.setDaemon(true);
                            return t;
                        });
        if (browserPool != null) {
            AtomicInteger renderSeq = new AtomicInteger();
            int count = Math.max(1, cfg.browserCount);
            renderPool =
                    new ThreadPoolExecutor(
                            count,
                            count,
                            0,
                            TimeUnit.MILLISECONDS,
                            new LinkedBlockingQueue<>(),
                            task -> {
                                Thread thread =
                                        new Thread(
                                                task,
                                                "browser-worker-" + renderSeq.incrementAndGet());
                                thread.setDaemon(true);
                                return thread;
                            });
        }
        listener.onLog(
                "开始检查: "
                        + cfg.startUrl
                        + "  (线程数 "
                        + cfg.threads
                        + "，动态渲染: "
                        + cfg.renderMode.label
                        + ")");
        if (restored != null && !records.isEmpty()) {
            pending.incrementAndGet();
            try {
                Set<String> redo = new LinkedHashSet<>(restored.httpJobs.keySet()); redo.addAll(restored.browserUrls); redo.addAll(restored.textUrls);
                records.values().stream().filter(r -> !r.browserNetwork && r.level == LinkRecord.Level.PENDING)
                        .forEach(r -> redo.add(r.url));
                listener.onLog("恢复断点：保留已完成结果，重新执行 " + redo.size() + " 个未完成页面；浏览器页面从该页重新开始。");
                java.util.Map<String, LinkRecord> byUrl = new java.util.HashMap<>();
                records.values().stream().filter(r -> !r.browserNetwork).forEach(r -> byUrl.put(r.url, r));
                for (String url : redo) {
                    LinkRecord rec = byUrl.get(url);
                    if (rec == null) continue;
                    HttpJob job = restored.httpJobs.get(url);
                    submitHttp(rec, rec.depth, null, job == null ? 0 : job.attempt,
                            job == null ? 0 : Math.max(0, Math.min(30000, job.readyAt - System.currentTimeMillis())));
                }
            } finally { taskDone(); }
            return;
        }
        if (recheck != null) {
            pending.incrementAndGet();
            try {
                listener.onLog("异常复查：" + recheck.targets.size() + " 个目标，仅访问 " + recheck.pages.size() + " 个指定页面，不扩展整站");
                for (String page : recheck.pages) enqueue(page, 0, null);
            } finally { taskDone(); }
            return;
        }
        if (cfg.autoProtocol) {
            pending.incrementAndGet();
            pool.execute(
                    () -> {
                        boolean entered = false;
                        try {
                            entered = enterWork(); if (!entered) return;
                            StartProtocolResolver.Result selection =
                                    StartProtocolResolver.resolve(cfg.startUrl, fetcher);
                            if (stopped) return;
                            effectiveStartUrl = selection.url();
                            rootHost = UrlUtil.hostOf(effectiveStartUrl);
                            protocolSelection = selection.detail();
                            listener.onLog(protocolSelection);
                            enqueue(effectiveStartUrl, 0, null, selection.response());
                        } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                        finally {
                            if (entered) leaveWork();
                            taskDone();
                        }
                    });
        } else enqueue(cfg.startUrl, 0, null);
        if (pending.get() == 0) {
            linksDone();
        }
    }

    /** 请求停止检测，并中断尚未完成的工作。 */
    public void stop() {
        if (finished.get()) {
            return;
        }
        stopped = true;
        synchronized (checkpointGate) { checkpointGate.notifyAll(); }
        listener.onLog("用户停止检查，正在结束并关闭浏览器...");
        if (retryTimer != null) pending.addAndGet(-retryTimer.shutdownNow().size());
        if (pool != null) {
            pending.addAndGet(-pool.shutdownNow().size());
        }
        if (renderPool != null) pending.addAndGet(-renderPool.shutdownNow().size());
        if (textPool != null) textPending.addAndGet(-textPool.shutdownNow());
        if (browserPool != null) browserPool.close();
        finish();
    }

    /** 等待所有工作线程结束，避免退出保存与尚未完成的检测同时修改结果。 */
    public void awaitStopped() throws java.io.IOException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        for (java.util.concurrent.ExecutorService executor :
                new java.util.concurrent.ExecutorService[] {retryTimer, pool, renderPool}) {
            if (executor == null) continue;
            try {
                long remaining = deadline - System.nanoTime();
                if (!executor.isTerminated() && (remaining <= 0
                        || !executor.awaitTermination(remaining, TimeUnit.NANOSECONDS))) {
                    throw new java.io.IOException("检测线程尚未结束，已取消退出，请稍后重试");
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException("等待检测停止被中断，已取消退出", ex);
            }
        }
        if (textPool != null) {
            try {
                if (!textPool.awaitTermination(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS))
                    throw new java.io.IOException("校对线程尚未结束，已取消退出，请稍后重试");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException("等待校对停止被中断，已取消退出", ex);
            }
        }
    }

    /** 获取当前已发现的访问异常及敏感信息命中快照，同一记录只返回一次。 */
    public List<LinkRecord> getIssues() {
        return new ArrayList<>(new LinkedHashSet<>(issues));
    }

    /** 获取所有已发现的链接，包括被排除的记录。 */
    public List<LinkRecord> getAllRecords() {
        List<LinkRecord> all = new ArrayList<>(records.values());
        all.addAll(excludedRecords.values());
        return all;
    }

    /** 汇总当前检测进度、结果和队列状态。 */
    public Summary summary() {
        Summary s = new Summary();
        s.site = siteName;
        s.startUrl = effectiveStartUrl;
        s.protocolSelection = protocolSelection;
        if (recheck != null) {
            s.recheckSourceId = recheck.sourceId;
            s.recheckTargets = recheck.targets.size();
            java.util.Map<String, java.util.List<LinkRecord>> grouped = new java.util.HashMap<>();
            records.values().stream().filter(r -> r.previousLevel != null).forEach(r ->
                    grouped.computeIfAbsent(RecheckPlan.key(r), key -> new ArrayList<>()).add(r));
            for (var group : grouped.values()) {
                if (group.stream().allMatch(r -> "已恢复".equals(r.recheckOutcome))) s.recheckRecovered++;
                else if (group.stream().anyMatch(r -> "仍需关注".equals(r.recheckOutcome))) s.recheckRemaining++;
            }
            s.recheckUnverified = s.recheckTargets - s.recheckRecovered - s.recheckRemaining;
        }
        s.ownerEmail = cfg.ownerEmail;
        s.startTime = startTime;
        long end = endTime > 0 ? endTime : System.currentTimeMillis();
        s.durationMs = previousDurationMs + (segmentStarted > 0 ? Math.max(0, end - segmentStarted) : 0);
        s.paused = paused;
        s.discovered = records.size() + excludedRecords.size();
        s.excluded = excludedRecords.size();
        s.config = cfg.copyForSite(cfg.startUrl);
        s.checked = checked.get();
        s.pagesParsed = pagesParsed.get();
        s.renderedPages = renderedPages.get();
        s.renderRequested = renderRequested.get();
        s.renderFailures = java.util.Map.copyOf(renderFailures);
        s.renderResults = java.util.Map.copyOf(renderResults);
        s.retryQueued = retryTimer == null ? 0 : retryTimer.getQueue().size();
        s.httpActive = Math.max(0, activeWork.get() - activeBrowserWork.get() - activeTextWork.get());
        s.textActive = activeTextWork.get(); s.textQueued = textPool == null ? 0 : textPool.queued(); s.textMs = textMs.sum();
        s.textCompleted = textCompleted.get(); s.textFailed = textFailed.get();
        s.lastTextCompletedAt = lastTextCompletedAt; s.linksFinished = linksFinished.get();
        s.browserActive = activeBrowserWork.get();
        s.httpQueued = (pool == null ? 0 : pool.getQueue().size()
                + Math.max(0, pool.getActiveCount() - s.httpActive)) + s.retryQueued;
        s.timingAvailable = true; s.interactionMs = interactionMs.sum();
        s.retries = retries.get();
        s.httpMs = httpMs.sum(); s.retryWaitMs = retryMs.sum(); s.browserMs = browserMs.sum();
        s.navigationMs = navigationMs.sum(); s.initialWaitMs = stableMs.sum();
        s.slowPages = slowPages.entrySet().stream()
                .sorted(java.util.Map.Entry.<String, Long>comparingByValue().reversed()).limit(20)
                .collect(java.util.stream.Collectors.toMap(java.util.Map.Entry::getKey, java.util.Map.Entry::getValue,
                        (a, b) -> a, java.util.LinkedHashMap::new));
        s.browserQueued = renderPool == null ? 0 : renderPool.getQueue().size()
                + Math.max(0, renderPool.getActiveCount() - s.browserActive);
        s.pending = Math.max(0, pending.get()) + Math.max(0, textPending.get());
        s.broken = broken.get();
        s.warn = warn.get();
        s.stopped = stopped;
        s.finished = finished.get();
        return s;
    }

    // ------------------------------------------------------------------

    private void enqueue(String url, int depth, String from) {
        enqueue(url, depth, from, null);
    }

    private void enqueue(String url, int depth, String from, HttpFetcher.Response initialResponse) {
        synchronized (checkpointGate) { enqueueLocked(url, depth, from, initialResponse, null); }
    }
    private void enqueueLocked(String url, int depth, String from, HttpFetcher.Response initialResponse,
            String sourceLocation) {
        if (stopped || url == null || (recheck != null && from != null)) {
            return;
        }
        boolean internal = isInternal(url);
        String exclusion =
                !internal && !cfg.checkExternal
                        ? "未启用站外检查"
                        : from != null && isExcluded(url) ? "匹配 URL 排除规则" : null;
        if (exclusion != null) {
            LinkRecord skipped =
                    excludedRecords.computeIfAbsent(
                            url,
                            key -> {
                                LinkRecord value = new LinkRecord(siteName, key, internal);
                                value.level = LinkRecord.Level.SKIPPED;
                                value.excludedReason = exclusion;
                                value.error = exclusion;
                                return value;
                            });
            if (from != null) addSource(skipped, from, sourceLocation);
            return;
        }
        String recordKey = recheck == null && internal ? UrlUtil.dedupKey(url, cfg.ignoredQueryParameters) : url;
        LinkRecord rec = records.computeIfAbsent(recordKey, k -> new LinkRecord(siteName, url, internal));
        if (!rec.url.equals(url) && rec.urlAliases.size() < 100) rec.urlAliases.add(url);
        rec.contentDetectionEnabled = rec.internal && cfg.checkSensitiveContent;
        rec.textDetectionEnabled = rec.internal && cfg.textDetection.enabled();
        rec.dynamicState = rec.dynamicState == null ? "待判断" : rec.dynamicState;
        if (from != null) {
            addSource(rec, from, sourceLocation);
        }
        if (!rec.claim()) {
            return;
        }
        if (recheck != null) recheck.annotate(rec);
        rec.depth = depth;
        submitHttp(rec, depth, initialResponse, 0, 0);
    }

    private static void addSource(LinkRecord record, String from, String location) {
        if (location == null || !record.sources.contains(from)) record.addSource(from);
        record.addSourceLocation(from, location);
    }

    /** 重试计时只负责重新入队，不执行网络请求；延迟期间仍计入任务生命周期。 */
    private void submitHttp(LinkRecord rec, int depth, HttpFetcher.Response initial, int attempt, long delay) {
        HttpJob job = new HttpJob(rec.url, depth, attempt, delay);
        synchronized (checkpointGate) {
            if (stopped) return;
            unfinishedHttp.put(rec.url, job);
            pending.incrementAndGet();
        }
        Runnable work = () -> {
            long began = System.nanoTime();
            boolean entered = false;
            try {
                entered = enterWork(); if (!entered) return;
                began = System.nanoTime();
                process(rec, depth, initial, attempt);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("Crawler 操作异常", ex);
                if (!stopped) listener.onLog("处理异常 " + rec.url + " : " + ex);
            } finally {
                if (entered) { slowPages.merge(rec.url, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began), Long::sum); leaveWork(); }
                synchronized (checkpointGate) { unfinishedHttp.remove(rec.url, job); }
                taskDone();
            }
        };
        Runnable dispatch = () -> {
            try { pool.execute(work); }
            catch (RejectedExecutionException ex) { taskDone(); }
        };
        try {
            if (delay > 0) {
                long began = System.nanoTime();
                retryTimer.schedule(() -> {
                    retryMs.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began));
                    dispatch.run();
                }, delay, TimeUnit.MILLISECONDS);
            } else dispatch.run();
        } catch (RejectedExecutionException ex) { taskDone(); }
    }

    private void taskDone() {
        if (pending.decrementAndGet() == 0) {
            linksDone();
        }
    }

    private void linksDone() {
        if (stopped || !linksFinishing.compareAndSet(false, true)) return;
        if (retryTimer != null) retryTimer.shutdown();
        if (pool != null) pool.shutdown();
        if (renderPool != null) renderPool.shutdown();
        if (browserPool != null) browserPool.close();
        textEngine.releasePreparedTexts();
        linksFinished.set(true);
        listener.onLog("链接扫描完成；剩余校对 " + textPending.get() + " 个快照，后台继续处理。");
        try { listener.onLinksFinished(); }
        finally {
            linksNotified = true;
            if (textPending.get() == 0) finish();
        }
    }

    private void textDone() {
        if (textPending.decrementAndGet() == 0 && linksNotified) finish();
    }

    private void finish() {
        if (finished.compareAndSet(false, true)) {
            endTime = System.currentTimeMillis();
            textEngine.releaseCaches();
            if (retryTimer != null) retryTimer.shutdown();
            if (pool != null) {
                pool.shutdown();
            }
            if (renderPool != null) renderPool.shutdown();
            if (textPool != null) textPool.shutdown();
            if (browserPool != null) {
                browserPool.close();
            }
            records.values().forEach(r -> {
                if (r.textScan != null) synchronized (r.textScan) {
                    if (r.textScan.pendingTasks > 0) {
                        r.textScan.partial = true; r.textScan.pendingTasks = 0;
                        if (r.textScan.modelEnabled) r.textScan.modelState = "未完成（任务已停止）";
                        if (r.textScan.dictionaryEnabled) r.textScan.dictionaryState = "未完成（任务已停止）";
                    }
                }
                if (r.dynamicState != null && (r.dynamicState.startsWith("等待") || r.dynamicState.startsWith("正在") || r.dynamicState.equals("待判断")))
                    r.dynamicState = stopped ? "未完成（任务已停止）" : "未完成（未取得完整结果）";
                if (renderFailures.containsKey(r.url)) r.dynamicState = "未完成：" + renderFailures.get(r.url);
            });
            if (recheck != null) finalizeRecheck();
            Summary s = summary();
            listener.onLog(
                    String.format(
                            "检查%s：共发现 %d 个链接，检查 %d 个，解析页面 %d 个(含浏览器渲染 %d 个)，失效 %d，警告 %d，用时 %ds",
                            stopped
                                    ? "已停止"
                                    : !s.renderFailures.isEmpty()
                                            ? "部分完成（动态扫描未完成 " + s.renderFailures.size() + " 页）"
                                            : s.textFailed > 0 ? "部分完成（校对不完整/失败 " + s.textFailed + " 个快照）" : "完成",
                            s.discovered,
                            s.checked,
                            s.pagesParsed,
                            s.renderedPages,
                            s.broken,
                            s.warn,
                            s.durationMs / 1000));
            if (recheck != null)
                listener.onLog("整改复查结果：目标 " + s.recheckTargets + "，已恢复 " + s.recheckRecovered
                        + "，仍需关注 " + s.recheckRemaining + "，未完成/未复现 " + s.recheckUnverified);
            listener.onFinished(stopped);
        }
    }

    private void finalizeRecheck() {
        java.util.Map<String, List<LinkRecord>> observed = new java.util.HashMap<>();
        java.util.stream.Stream.concat(records.values().stream(), excludedRecords.values().stream())
                .forEach(r -> observed.computeIfAbsent(RecheckPlan.key(r), key -> new ArrayList<>()).add(r));
        for (LinkRecord previous : recheck.targets) {
            List<LinkRecord> matches = observed.get(RecheckPlan.key(previous));
            if (matches == null) {
                LinkRecord current = new LinkRecord(previous.site, previous.url, previous.internal);
                current.browserNetwork = previous.browserNetwork;
                current.requestMethod = previous.requestMethod;
                current.requestType = previous.requestType;
                recheck.annotate(current);
                current.level = stopped ? LinkRecord.Level.PENDING : LinkRecord.Level.WARN;
                current.error = stopped ? "复查已停止，未执行" : "来源页未触发原接口，无法确认整改结果，需人工确认";
                current.recheckOutcome = stopped ? "未复查" : "未复现，需人工确认";
                records.put("recheck-unobserved\0" + RecheckPlan.key(previous), current);
                listener.onChecked(current);
                if (!stopped) { warn.incrementAndGet(); issues.add(current); listener.onIssue(current); }
                continue;
            }
            for (LinkRecord current : matches) {
                if (current.level == LinkRecord.Level.SKIPPED) {
                    current.recheckOutcome = "已排除：" + current.excludedReason;
                    continue;
                }
                boolean missingSensitiveCoverage = previous.contentScan != null && previous.contentScan.hasFindings()
                        && (current.contentScan == null || !current.contentScan.checked || current.contentScan.partial);
                boolean missingDynamicCoverage = recheck.failedPages.contains(previous.url)
                        && !renderResults.getOrDefault(previous.url, "").startsWith("渲染完成");
                boolean missingTextCoverage = previous.hasTextFindings()
                        && (Boolean.FALSE.equals(current.textDetectionEnabled) || current.textScan == null || !current.textScan.completeFor(previous.textScan));
                if (stopped || current.level == LinkRecord.Level.PENDING || renderFailures.containsKey(current.url)
                        || (current.level == LinkRecord.Level.OK && (missingSensitiveCoverage || missingDynamicCoverage || missingTextCoverage))) {
                    current.recheckOutcome = "未完成，需人工确认";
                    if (!stopped && (current.level == LinkRecord.Level.PENDING || current.level == LinkRecord.Level.OK)) {
                        current.level = LinkRecord.Level.WARN;
                        current.error = (current.error == null ? "" : current.error + "；") + "复查覆盖不足，需人工确认";
                        warn.incrementAndGet();
                        issues.add(current);
                        listener.onIssue(current);
                    }
                } else if (current.hasTextFindings() || current.contentScan != null && current.contentScan.hasFindings()) current.recheckOutcome = "仍需关注";
                else if (current.level == LinkRecord.Level.OK) current.recheckOutcome = "已恢复";
                else current.recheckOutcome = "仍需关注";
            }
        }
    }

    private void process(LinkRecord rec, int depth, HttpFetcher.Response initialResponse, int attempt)
            throws Exception {
        if (stopped) {
            return;
        }
        if (cfg.delayMs > 0) {
            Thread.sleep(cfg.delayMs);
        }
        boolean wantParse = recheck != null ||
                rec.internal
                        && (cfg.maxDepth <= 0 || depth < cfg.maxDepth)
                        && (cfg.maxPages <= 0 || pagesParsed.get() < cfg.maxPages || parsedUrls.contains(rec.url));

        long began = System.nanoTime();
        HttpFetcher.Response r;
        try { r = check(rec, rec.internal && (wantParse || cfg.checkResources || cfg.checkSensitiveContent || cfg.textDetection.enabled()), initialResponse); }
        finally { httpMs.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)); }
        if (!stopped && attempt < 2 && (r.status == 429 || r.status == 503 || r.warning != null
                || (r.error != null && r.retryable && attempt == 0))) {
            long delay = r.error != null && r.status != 429 && r.status != 503 && r.warning == null
                    ? 1000L : retryDelay(r, attempt);
            retries.incrementAndGet();
            submitHttp(rec, depth, null, attempt + 1, delay);
            return;
        }
        if (stopped) {
            return;
        }
        rec.apply(r);
        boolean contentInScope = rec.internal && isInternal(r.finalUrl == null ? rec.url : r.finalUrl);
        rec.contentDetectionEnabled = contentInScope && cfg.checkSensitiveContent;
        String decodedContent = null;
        rec.textDetectionEnabled = contentInScope && cfg.textDetection.enabled();
        if (contentInScope && cfg.textDetection.enabled() && r.body != null && r.contentType != null
                && r.contentType.toLowerCase(java.util.Locale.ROOT).contains("html")) {
            decodedContent = decodeContent(r);
            submitText(rec, textEngine.prepare(decodedContent, rec.url, "HTTP", r.bodyTruncated));
        }
        rec.dynamicState = browserPool == null ? "未执行（动态渲染已关闭）"
                : "无需动态渲染或不在解析范围";
        if (contentInScope && cfg.checkSensitiveContent && r.body != null) {
            var scan = new io.github.xunlian.model.ContentScan();
            scan.inspect(decodedContent == null ? decodeContent(r) : decodedContent, "HTTP 源码");
            scan.partial |= r.bodyTruncated;
            rec.contentScan = scan;
        }
        checked.incrementAndGet();
        listener.onChecked(rec);
        if (rec.level == LinkRecord.Level.BROKEN) {
            broken.incrementAndGet();
            issues.add(rec);
            listener.onIssue(rec);
        } else if (rec.level == LinkRecord.Level.WARN) {
            warn.incrementAndGet();
            issues.add(rec);
            listener.onIssue(rec);
        } else if (rec.hasTextFindings() || rec.contentScan != null && rec.contentScan.hasFindings()) {
            notifyContentIssue(rec);
        }

        boolean externalHttpsCandidate =
                !rec.internal
                        && !r.isOk()
                        && (r.error == null || r.retryable)
                        && UrlUtil.httpsUpgradeOf(r.finalUrl == null ? rec.url : r.finalUrl) != null;
        if (r.needsBrowserReview() || (externalHttpsCandidate && browserPool != null)) {
            boolean entryHandshakeInterrupted = recheck == null && depth == 0 && r.tlsHandshakeInterrupted;
            if (browserPool == null) {
                rec.applyBrowserReview(BrowserReview.unavailable("动态渲染已关闭，未执行浏览器复核，需人工确认"));
                if (entryHandshakeInterrupted)
                    renderFailures.put(rec.url, "入口 HTTPS 握手中断，浏览器复核已关闭，站点扫描未展开");
            } else {
                rec.dynamicState = "等待浏览器复核";
                rec.applyBrowserReview(BrowserReview.unavailable("等待浏览器复核"));
                submitBrowser(rec.url, () -> reviewWithBrowser(rec, depth, wantParse, entryHandshakeInterrupted));
            }
            return;
        }
        parsePage(rec, depth, wantParse, r, false);
    }

    private static String decodeContent(HttpFetcher.Response response) throws java.io.IOException {
        var document = Jsoup.parse(new ByteArrayInputStream(response.body), response.charset,
                response.finalUrl == null ? "" : response.finalUrl);
        return new String(response.body, document.charset());
    }

    private void mergeContent(LinkRecord rec, io.github.xunlian.model.ContentScan scan) {
        if (!rec.internal || !isInternal(rec.finalUrl == null ? rec.url : rec.finalUrl) || !cfg.checkSensitiveContent || scan == null || stopped) return;
        synchronized (rec) {
            boolean hadFindings = rec.contentScan != null && rec.contentScan.hasFindings();
            if (rec.contentScan == null) rec.contentScan = new io.github.xunlian.model.ContentScan();
            rec.contentScan.merge(scan);
            if (!hadFindings && rec.contentScan.hasFindings() && rec.level == LinkRecord.Level.OK) {
                issues.add(rec);
                listener.onIssue(rec);
            }
        }
    }

    private void mergeText(LinkRecord rec, io.github.xunlian.model.TextScan scan) {
        if (!rec.internal || !isInternal(rec.finalUrl == null ? rec.url : rec.finalUrl) || !cfg.textDetection.enabled() || scan == null || stopped) return;
        synchronized (rec) {
            boolean hadFindings = rec.hasTextFindings();
            rec.textDetectionEnabled = true;
            if (rec.textScan == null) rec.textScan = scan;
            else rec.textScan.merge(scan);
            if (!hadFindings && rec.hasTextFindings() && rec.level == LinkRecord.Level.OK) {
                notifyContentIssue(rec);
            }
        }
    }

    private void notifyContentIssue(LinkRecord record) {
        synchronized (record) {
            if (!issues.contains(record)) { issues.add(record); listener.onIssue(record); }
        }
    }

    private void submitText(LinkRecord record, io.github.xunlian.text.TextDetectionEngine.PreparedText prepared) {
        if (stopped || textPool == null || !record.internal || !isInternal(record.finalUrl == null ? record.url : record.finalUrl)) return;
        synchronized (checkpointGate) {
            if (stopped) return;
            unfinishedText.merge(record.url, 1, Integer::sum); textPending.incrementAndGet();
            synchronized (record) {
                if (record.textScan == null) record.textScan = textEngine.waiting();
                synchronized (record.textScan) { record.textScan.pendingTasks++; }
            }
        }
        java.util.function.BiConsumer<io.github.xunlian.text.TextDetectionEngine.PreparedText, Exception> task = (snapshot, failure) -> {
            boolean entered = false;
            long began = System.nanoTime();
            try {
                synchronized (checkpointGate) { if (!stopped) { activeWork.incrementAndGet(); activeTextWork.incrementAndGet(); entered = true; } }
                if (entered) {
                    if (failure != null || snapshot == null) throw new IllegalStateException("读取校对暂存失败", failure);
                    var result = textEngine.inspect(snapshot);
                    mergeText(record, result);
                    if (result.partial) textFailed.incrementAndGet();
                    textCompleted.incrementAndGet(); lastTextCompletedAt = System.currentTimeMillis();
                    if (!stopped) listener.onChecked(record);
                }
            } catch (RuntimeException ex) {
                markTextFailure(record, "校对执行失败，需重新校对");
            } finally {
                synchronized (record) { synchronized (record.textScan) {
                    record.textScan.pendingTasks = Math.max(0, record.textScan.pendingTasks - 1);
                    if (stopped) {
                        record.textScan.partial = true;
                        if (record.textScan.modelEnabled) record.textScan.modelState = "未完成（任务已停止）";
                        if (record.textScan.dictionaryEnabled) record.textScan.dictionaryState = "未完成（任务已停止）";
                    }
                } }
                synchronized (checkpointGate) { unfinishedText.computeIfPresent(record.url, (key, count) -> count <= 1 ? null : count - 1); }
                if (entered) { textMs.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)); activeTextWork.decrementAndGet(); leaveWork(); }
                textDone();
            }
        };
        try { textPool.submit(prepared, task); }
        catch (RejectedExecutionException ex) {
            markTextFailure(record, ex.getMessage());
            synchronized (record.textScan) { record.textScan.pendingTasks = Math.max(0, record.textScan.pendingTasks - 1); }
            synchronized (checkpointGate) { unfinishedText.computeIfPresent(record.url, (key, count) -> count <= 1 ? null : count - 1); }
            textDone();
        }
    }

    private void markTextFailure(LinkRecord record, String reason) {
        textFailed.incrementAndGet();
        synchronized (record.textScan) {
            record.textScan.partial = true;
            if (record.textScan.modelEnabled) record.textScan.modelState = "未完成（" + reason + "）";
            if (record.textScan.dictionaryEnabled) record.textScan.dictionaryState = "未完成（" + reason + "）";
        }
        if (!stopped) listener.onLog(reason + "：" + record.url);
    }

    /** 记录浏览器已执行的接口请求，不重复发送，也不把接口响应当作 HTML 继续爬取。 */
    void recordBrowserRequest(
            BrowserNetworkRequest request,
            int depth,
            String page) {
        if (stopped) return;
        String url = UrlUtil.normalize(request.url());
        if (recheck != null && !recheck.acceptsNetwork(url, request.method(), request.type())) return;
        if (url == null) return;
        boolean internal = isInternal(url);
        String exclusion =
                !internal && !cfg.checkExternal
                        ? "未启用站外检查"
                        : isExcluded(url) ? "匹配 URL 排除规则" : null;
        if (exclusion == null) exclusion = browserRequestExclusion(request, url);
        // 同 URL 的 GET/POST、不同状态和失败证据分别保留，避免用成功结果覆盖失败。
        String key =
                "browser-network\0"
                        + request.type()
                        + "\0"
                        + request.method()
                        + "\0"
                        + url
                        + "\0"
                        + request.status()
                        + "\0"
                        + request.completed()
                        + "\0"
                        + request.failure();
        var target = exclusion == null ? records : excludedRecords;
        LinkRecord record =
                target.computeIfAbsent(key, k -> new LinkRecord(siteName, url, internal));
        record.addSource(request.source() == null ? page : request.source());
        if (!record.claim()) {
            if (exclusion == null) mergeContent(record, request.contentScan());
            return;
        }
        record.contentDetectionEnabled = internal && cfg.checkSensitiveContent;
        record.textDetectionEnabled = false;
        record.dynamicState = "不适用（浏览器接口响应）";
        record.browserNetwork = true;
        record.requestMethod = request.method();
        record.requestType = request.type();
        if (recheck != null) recheck.annotate(record);
        record.depth = depth;
        record.status = request.status();
        record.finalUrl = url;
        record.contentType = request.mimeType();
        String prefix = "浏览器 " + request.type() + " " + request.method() + "：";
        if (exclusion != null) {
            record.level = LinkRecord.Level.SKIPPED;
            record.excludedReason = exclusion;
            record.error = prefix + exclusion;
            return;
        }
        if (!request.completed() || request.status() <= 0 || request.failure() != null) {
            record.level = LinkRecord.Level.WARN;
            record.error =
                    prefix
                            + (request.failure() == null
                                    ? "采集结束时请求尚未完成或状态未知"
                                    : "请求未完成，" + request.failure())
                            + "，需人工确认";
        } else {
            var response = new HttpFetcher.Response();
            response.status = request.status();
            response.finalUrl = url;
            record.apply(response);
            record.error = prefix + "HTTP " + request.status() + "；" + record.error;
        }
        if (internal && cfg.checkSensitiveContent && request.contentScan() != null) {
            record.contentScan = request.contentScan();
        }
        checked.incrementAndGet();
        if (record.level == LinkRecord.Level.BROKEN) {
            broken.incrementAndGet();
            issues.add(record);
            listener.onIssue(record);
        } else if (record.level == LinkRecord.Level.WARN) {
            warn.incrementAndGet();
            issues.add(record);
            listener.onIssue(record);
        } else if (record.contentScan != null && record.contentScan.hasFindings()) {
            issues.add(record);
            listener.onIssue(record);
        }
        listener.onChecked(record);
    }

    private static String browserRequestExclusion(BrowserNetworkRequest request, String url) {
        var uri = java.net.URI.create(url);
        String path = uri.getPath();
        if ("GET".equals(request.method()) && path != null && path.endsWith("/itsgonnafail")
                && ("WebSocket".equalsIgnoreCase(request.type())
                    || (request.failure() != null && request.failure().contains("NS_ERROR_WEBSOCKET_CONNECTION_REFUSED"))))
            return "浏览器 WebSocket 探测";
        if ("POST".equals(request.method()) && "cdn.yeefx.cn".equalsIgnoreCase(uri.getHost())
                && "/logcount.html".equals(path))
            return "浏览器统计上报";
        return null;
    }

    private void reviewWithBrowser(LinkRecord rec, int depth, boolean wantParse, boolean entryHandshakeInterrupted)
            throws Exception {
        listener.onLog((rec.status > 0 ? "HTTP " + rec.status : "未取得 HTTP 响应") + "，开始浏览器复核: " + rec.url);
        long started = System.currentTimeMillis();
        rec.dynamicState = "正在浏览器复核";
        listener.onChecked(rec);
        BrowserReview review;
        String reviewUrl = !rec.internal && rec.finalUrl != null ? rec.finalUrl : rec.url;
        try {
            review = browserPool.review(reviewUrl);
        } catch (InterruptedException ex) {
            rec.dynamicState = "浏览器复核已停止，未确认访问";
            rec.applyBrowserReview(BrowserReview.unavailable("浏览器复核已停止，需人工确认"));
            listener.onChecked(rec);
            throw ex;
        }
        if (stopped) return;
        rec.elapsedMs += System.currentTimeMillis() - started;
        boolean reviewInScope = rec.internal && isInternal(review.finalUrl() == null ? rec.url : review.finalUrl());
        if (reviewInScope) {
            for (var request : review.networkRequests())
                recordBrowserRequest(request, depth + 1, rec.url);
            if (review.networkIncomplete())
                renderFailures.put(rec.url, "浏览器网络请求采集不完整（日志不可用或达到单页 5000 条上限）");
        }
        synchronized (rec) {
            LinkRecord.Level previousLevel = rec.level;
            rec.applyBrowserReview(review);
            if (previousLevel != rec.level && rec.level == LinkRecord.Level.OK) {
                if (previousLevel == LinkRecord.Level.WARN) warn.decrementAndGet();
                if (previousLevel == LinkRecord.Level.BROKEN) broken.decrementAndGet();
                if (!rec.hasTextFindings() && (rec.contentScan == null || !rec.contentScan.hasFindings()))
                    issues.removeIf(record -> record == rec);
            }
        }
        rec.contentDetectionEnabled = reviewInScope && cfg.checkSensitiveContent;
        rec.textDetectionEnabled = reviewInScope && cfg.textDetection.enabled();
        if (reviewInScope && cfg.textDetection.enabled() && review.html() != null)
            submitText(rec, textEngine.prepare(review.html(), rec.url, "浏览器复核", false));
        rec.dynamicState = review.accessible() ? "浏览器复核完成（未模拟额外业务操作）" : "浏览器未确认正常访问，需人工确认";
        if (reviewInScope && cfg.checkSensitiveContent && review.html() != null) {
            var scan = new io.github.xunlian.model.ContentScan();
            scan.inspect(review.html(), "浏览器复核源码");
            mergeContent(rec, scan);
        }
        listener.onLog(rec.url + "：" + review.detail());
        listener.onChecked(rec);
        if (!review.accessible()) {
            if (!entryHandshakeInterrupted) return;
            if (!reviewInScope || review.status() != 200 || review.html() == null || review.html().isBlank()) {
                renderFailures.put(rec.url, "入口 HTTPS 握手中断，浏览器未确认访问，站点扫描未展开");
                return;
            }
            renderFailures.put(rec.url, "入口页面已返回 HTTP 200，已提取可用链接，页面未确认加载完整");
            listener.onLog(rec.url + "：继续提取浏览器已取得的页面链接，入口仍标记为未完成");
        }
        if (renderedUrls.add(rec.url)) renderedPages.incrementAndGet();
        HttpFetcher.Response snapshot = new HttpFetcher.Response();
        snapshot.status = review.status();
        snapshot.finalUrl = review.finalUrl();
        snapshot.body = review.html().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        snapshot.charset = "UTF-8";
        parsePage(rec, depth, wantParse, snapshot, true);
    }

    private void submitBrowser(String url, BrowserTask task) {
        if (stopped || renderPool == null) return;
        // 在 HTTP 任务结束前登记浏览器任务，两个队列共享生命周期计数。
        synchronized (checkpointGate) { unfinishedBrowser.add(url); pending.incrementAndGet(); }
        try {
            renderPool.execute(
                    () -> {
                        long began = System.nanoTime();
                        boolean entered = false;
                        try {
                            entered = enterWork(); began = System.nanoTime();
                            if (entered) { activeBrowserWork.incrementAndGet(); task.run(); }
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("Crawler 操作异常", ex);
                            if (!stopped) listener.onLog("浏览器处理异常 " + url + "：" + ex.getMessage());
                        } finally {
                            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began);
                            if (entered) { browserMs.add(elapsed); slowPages.merge(url, elapsed, Long::sum); activeBrowserWork.decrementAndGet(); leaveWork(); }
                            synchronized (checkpointGate) { unfinishedBrowser.remove(url); }
                            taskDone();
                        }
                    });
        } catch (RejectedExecutionException ex) {
            taskDone();
        }
    }

    private void parsePage(
            LinkRecord rec, int depth, boolean wantParse, HttpFetcher.Response r, boolean reviewed)
            throws Exception {
        if (recheck == null && depth == 0 && r.isOk() && r.finalUrl != null
                && UrlUtil.withinSiteDirectory(r.finalUrl, siteDirectory) && !isInternal(r.finalUrl)) {
            // 起始页跳转到了别的域名（如 example.com -> example.cn），以跳转后的域名为准
            rootHost = UrlUtil.hostOf(r.finalUrl);
            listener.onLog("起始页跳转到 " + r.finalUrl + "，以 " + rootHost + " 作为站内域名");
        }

        if (rec.internal && isInternal(r.finalUrl == null ? rec.url : r.finalUrl) && cfg.checkResources && r.isOk() && r.isCss() && r.body != null) {
            String css =
                    new String(
                            r.body,
                            r.charset == null
                                    ? java.nio.charset.StandardCharsets.UTF_8
                                    : java.nio.charset.Charset.forName(r.charset));
            for (String link : CssLinkExtractor.extract(css, r.finalUrl))
                enqueue(link, depth, rec.url);
            return;
        }
        if (!reviewed && r.contentType != null
                && !r.contentType.toLowerCase(java.util.Locale.ROOT).contains("html")) return;
        if (!rec.internal || !isInternal(r.finalUrl == null ? rec.url : r.finalUrl) || !wantParse || r.body == null || r.body.length == 0 || (recheck == null && !isInternal(r.finalUrl))) {
            return;
        }
        boolean firstParse = parsedUrls.add(rec.url);
        int n = firstParse ? pagesParsed.incrementAndGet() : pagesParsed.get();
        if (firstParse && cfg.maxPages > 0 && n > cfg.maxPages) {
            parsedUrls.remove(rec.url);
            pagesParsed.decrementAndGet();
            if (pageLimitLogged.compareAndSet(false, true)) {
                listener.onLog("已达到最大页面数 " + cfg.maxPages + "，不再解析新页面（剩余链接仍会检查）");
            }
            return;
        }
        Document doc = Jsoup.parse(new ByteArrayInputStream(r.body), r.charset, r.finalUrl);
        Set<String> links = extractStaticLinks(doc, r.finalUrl);
        for (String link : links) {
            enqueue(link, depth + 1, rec.url);
        }

        // 判断是否需要用 Firefox 142 渲染（处理 Vue/React 动态列表与 JS 分页）
        if (browserPool != null && !stopped && !reviewed) {
            String dynReason = null;
            if (cfg.renderMode == CrawlConfig.RenderMode.ALL) {
                dynReason = "全部渲染模式";
            } else if (cfg.renderMode == CrawlConfig.RenderMode.AUTO) {
                dynReason = DynamicDetector.reason(doc);
                String path = java.net.URI.create(rec.url).getPath();
                for (String rule : cfg.forceRenderPaths.split("\\r?\\n"))
                    if (!rule.isBlank() && !rule.trim().startsWith("#")
                            && Pattern.compile(rule.trim()).matcher(path).find()) {
                        dynReason = "匹配强制渲染路径"; break;
                    }
            }
            if (dynReason != null) {
                renderRequested.incrementAndGet();
                rec.dynamicState = "等待渲染";
                renderResults.put(rec.url, "等待渲染");
                listener.onLog("动态页面进入独立渲染队列: " + rec.url);
                String reason = dynReason;
                String renderUrl = r.finalUrl; // 队列不持有整个 HTTP 响应体
                submitBrowser(
                        rec.url,
                        () -> {
                            rec.dynamicState = "正在渲染";
                            renderResults.put(rec.url, "正在渲染");
                            int beforeCount = links.size();
                            listener.onLog("检测到动态页面 [" + reason + "]，启动浏览器渲染并自动翻页: " + rec.url);
                            BrowserPool.RenderResult rr;
                            try {
                                java.util.function.Consumer<String> onLink = link -> {
                                    String location = browserPool.currentLinkLocation();
                                    if (links.add(link) || location != null) {
                                        synchronized (checkpointGate) {
                                            enqueueLocked(link, depth + 1, rec.url, null, location);
                                        }
                                    }
                                };
                                var complete = recheck == null ? null : recheck.completionForPage(rec.url);
                                rr = browserPool.renderAndExtract(renderUrl, onLink, complete, prepared -> submitText(rec, prepared));
                            } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("Crawler 操作异常", ex);
                                renderFailures.put(
                                        rec.url,
                                        ex.getClass().getSimpleName() + ": " + ex.getMessage());
                                renderResults.put(rec.url, "未完成：" + renderFailures.get(rec.url));
                                rec.dynamicState = renderResults.get(rec.url);
                                throw ex;
                            }
                            navigationMs.add(rr.navigationMs);
                            stableMs.add(rr.initialWaitMs);
                            interactionMs.add(rr.interactionMs);
                            rec.dynamicState = rr.completed && !stopped ? "在本次范围内完成" : "未完成：" + rr.failureReason;
                            mergeContent(rec, rr.contentScan);
                            if (rr.textScan.checked || !rr.textScan.policy.isEmpty()) mergeText(rec, rr.textScan);
                            if ((!rr.completed || stopped) && rec.textScan != null) synchronized (rec.textScan) { rec.textScan.partial = true; }
                            for (var request : rr.networkRequests)
                                recordBrowserRequest(request, depth + 1, rec.url);
                            if (rr.completed && !stopped) {
                                if (renderedUrls.add(rec.url)) renderedPages.incrementAndGet();
                                renderResults.put(
                                        rec.url,
                                        "渲染完成；翻页 "
                                                + rr.pagesClicked
                                                + " 次；切换栏目 "
                                                + rr.tabsSwitched
                                                + " 次");
                            } else {
                                String failure =
                                        rr.failureReason == null ? "浏览器渲染未完成" : rr.failureReason;
                                renderFailures.put(rec.url, failure);
                                renderResults.put(rec.url, "未完成：" + failure);
                                listener.onLog("动态扫描未完成: " + rec.url + "；" + failure);
                            }
                            int newLinks = links.size() - beforeCount;
                            if (rr.pagesClicked > 0 || rr.tabsSwitched > 0 || newLinks > 0) {
                                listener.onLog(
                                        String.format(
                                                "渲染%s: %s (切换Tab %d 次，翻页 %d 次，新增链接 %d 个)",
                                                rr.completed ? "完成" : "未完成",
                                                rec.url,
                                                rr.tabsSwitched,
                                                rr.pagesClicked,
                                                newLinks));
                            }
                        });
            }
        }

        if (n % 50 == 0) {
            listener.onLog("已解析 " + n + " 个页面，当前: " + rec.url);
        }
    }

    private HttpFetcher.Response check(
            LinkRecord rec, boolean wantBody, HttpFetcher.Response initialResponse)
            throws InterruptedException {
        if (initialResponse != null) return initialResponse;
        if (rec.internal || wantBody) return fetcher.request(rec.url, "GET", wantBody);
        HttpFetcher.Response r = fetcher.request(rec.url, "HEAD", false);
        return !r.isOk() && !stopped ? fetcher.request(rec.url, "GET", false) : r;
    }

    static long retryDelay(HttpFetcher.Response response, int attempt) {
        if (response.retryAfter != null) {
            String value = response.retryAfter.trim();
            try {
                return Math.max(0L, Math.min(Long.parseLong(value), 30L)) * 1000L;
            } catch (NumberFormatException ignored) {
                try {
                    long until = java.time.ZonedDateTime.parse(value,
                            java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
                    return Math.max(0L, Math.min(30000L, until - System.currentTimeMillis()));
                } catch (java.time.format.DateTimeParseException invalid) { /* 使用默认退避 */ }
            }
        }
        return 2000L * (attempt + 1);
    }

    private Set<String> extractStaticLinks(Document doc, String baseUrl) {
        Set<String> out = new LinkedHashSet<>();
        for (Element e : doc.select("a[href], area[href]")) {
            add(out, e.absUrl("href"));
        }
        for (Element e : doc.select("iframe[src], frame[src]")) {
            add(out, e.absUrl("src"));
        }
        if (cfg.checkResources) {
            for (Element e :
                    doc.select(
                            "img[src], script[src], source[src], video[src], audio[src],"
                                    + " embed[src]")) {
                add(out, e.absUrl("src"));
            }
            for (Element e : doc.select("img[srcset], source[srcset]")) {
                String base = e.baseUri().isEmpty() ? baseUrl : e.baseUri();
                for (String candidate : parseSrcset(e.attr("srcset"))) {
                    add(out, UrlUtil.resolve(base, candidate));
                }
            }
            for (Element style : doc.select("style"))
                out.addAll(CssLinkExtractor.extract(style.data(), style.baseUri()));
            for (Element element : doc.select("[style]"))
                out.addAll(CssLinkExtractor.extract(element.attr("style"), element.baseUri()));
            for (Element e : doc.select("link[href]")) {
                String rel = e.attr("rel").toLowerCase(java.util.Locale.ROOT);
                if (rel.contains("preconnect") || rel.contains("dns-prefetch")) {
                    continue;
                }
                add(out, e.absUrl("href"));
            }
        }
        // 提取内联 <script> 中通过 document.write 拼接的链接（例如页脚中的网站地图、关于我们）
        for (Element script : doc.select("script:not([src])")) {
            String code = script.data();
            if (code == null || code.isEmpty()) {
                continue;
            }
            String unescaped = code.replace("\\/", "/");
            Matcher m = SCRIPT_HREF_PATTERN.matcher(unescaped);
            while (m.find()) {
                String raw = m.group(2).trim();
                if (raw.isEmpty()
                        || raw.contains("{")
                        || raw.contains("+")
                        || raw.startsWith("javascript:")) {
                    continue;
                }
                String resolved = UrlUtil.resolve(baseUrl, raw);
                add(out, resolved);
            }
        }
        return out;
    }

    /** 按 HTML srcset 规范提取候选图片地址，忽略宽/像素密度描述符与 data URI。 */
    static java.util.List<String> parseSrcset(String srcset) {
        java.util.List<String> urls = new java.util.ArrayList<>();
        if (srcset == null || srcset.isBlank()) {
            return urls;
        }
        int len = srcset.length();
        int i = 0;
        while (i < len) {
            while (i < len && (Character.isWhitespace(srcset.charAt(i)) || srcset.charAt(i) == ',')) {
                i++;
            }
            if (i >= len) break;
            int urlStart = i;
            while (i < len && !Character.isWhitespace(srcset.charAt(i))) {
                i++;
            }
            String token = srcset.substring(urlStart, i);
            if (token.endsWith(",")) {
                token = token.replaceAll(",+$", "");
            } else {
                while (i < len && srcset.charAt(i) != ',') {
                    i++;
                }
            }
            if (!token.isEmpty() && !token.toLowerCase(java.util.Locale.ROOT).startsWith("data:")) {
                urls.add(token);
            }
        }
        return urls;
    }

    private static void add(Set<String> out, String abs) {
        if (abs == null || abs.contains("@{") || abs.contains("{{")) {
            return;
        }
        String n = UrlUtil.normalize(abs);
        if (n != null) {
            out.add(n);
        }
    }

    private boolean isInternal(String url) {
        String host = UrlUtil.hostOf(url);
        if (host.isEmpty() || !UrlUtil.withinSiteDirectory(url, siteDirectory)) return false;
        if (UrlUtil.sameSite(host, rootHost)) {
            return true;
        }
        if (cfg.includeSubdomains) {
            String root = rootHost.startsWith("www.") ? rootHost.substring(4) : rootHost;
            return host.endsWith("." + root);
        }
        return false;
    }

    private boolean isExcluded(String url) {
        for (String t : excludeText) {
            if (url.contains(t)) {
                return true;
            }
        }
        for (Pattern p : excludeRegex) {
            if (p.matcher(url).find()) {
                return true;
            }
        }
        return false;
    }
}
