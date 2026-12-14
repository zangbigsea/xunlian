package io.github.xunlian.model;

import io.github.xunlian.browser.BrowserReview;
import io.github.xunlian.http.HttpFetcher;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 保存发现的链接、来源页面以及 HTTP 和浏览器检查结果。
 *
 * @author zanghaibin
 */
public class LinkRecord {

    /** 每个链接最多保存多少个来源页（大站点的导航栏链接会出现在每个页面，防止内存爆掉） */
    public static final int MAX_SOURCES = 500;

    /**
     * 定义链接检查结果的排除、待检查、正常、警告和失效级别。
     *
     * @author zanghaibin
     */
    public enum Level {
        SKIPPED("已排除"),
        PENDING("待检查"),
        OK("正常"),
        WARN("警告"),
        BROKEN("失效");

        public final String label;

        Level(String label) {
            this.label = label;
        }
    }

    /** 所属检测站点域名（批量检测时区分是哪个网站的任务） */
    public final String site;

    public final String url;
    public final boolean internal;

    /** 引用了该链接的页面（最多 MAX_SOURCES 个） */
    public final Set<String> sources = ConcurrentHashMap.newKeySet();
    public final java.util.Map<String, String> sourceLocations = new ConcurrentHashMap<>();

    /** 引用该链接的页面总数 */
    public final AtomicInteger refCount = new AtomicInteger();

    private final AtomicBoolean claimed = new AtomicBoolean(false);

    /** 原子地领取检测任务，避免同一个 URL 重复进入执行队列。 */
    public boolean claim() {
        return claimed.compareAndSet(false, true);
    }

    public volatile boolean browserNetwork;
    public volatile String requestMethod;
    public volatile String requestType;
    public volatile int depth;
    public volatile Level level = Level.PENDING;
    public volatile int status = -1;
    public volatile String error;
    /** 保留 HTTP 客户端的异常或警告，供浏览器复核后的结果展示。 */
    public volatile String httpFailure;
    public volatile String finalUrl;
    public volatile long elapsedMs;
    public volatile int browserStatus = -1;
    public volatile Boolean browserAccessible;
    public volatile String browserFinalUrl;
    public volatile String browserResult;
    public volatile String browserTitle;
    public volatile String browserResponseSnippet;
    public volatile String contentType;
    public volatile String responseSnippet;
    public volatile String accessRestriction;
    public volatile String server;
    public volatile String excludedReason;
    public volatile ContentScan contentScan;
    public volatile TextScan textScan;
    public volatile Boolean textDetectionEnabled;

    public String textSummary() {
        if (level == Level.SKIPPED) return "未检测（已排除）";
        if (Boolean.FALSE.equals(textDetectionEnabled)) return "未启用";
        return textScan == null ? "未检测（未取得网页文本或旧版未记录）" : textScan.summary();
    }

    public boolean hasTextFindings() { return textScan != null && textScan.hasFindings(); }
    public volatile Boolean contentDetectionEnabled;
    public volatile String dynamicState;
    /** 被显式参数去重规则合并的原始地址，最多保留 100 条。 */
    public final Set<String> urlAliases = ConcurrentHashMap.newKeySet();

    public volatile ManualReview manualReview;
    public String manualSummary() {
        return manualReview == null ? "未作人工判断" : manualReview.status(this, System.currentTimeMillis());
    }
    public String manualDetails() {
        return manualReview == null ? "未作人工判断；自动检测结论保持不变" : manualReview.details(this);
    }

    public String accessSummary() {
        if (level == Level.SKIPPED) return "已排除，未检测";
        String access = status > 0 ? "HTTP " + status : "未取得 HTTP 响应";
        if (Boolean.TRUE.equals(browserAccessible)) access += "；浏览器已确认访问正常（原始 HTTP 结果保留）";
        else if (httpFailure != null) access += "；" + httpFailure;
        else if (status >= 200 && status < 300) access += "；访问成功";
        else if (status == 403 && !internal) access += "；扫描请求被拒绝，浏览器可访问性待确认";
        else if (status >= 400) access += "；请求异常，见原始原因";
        if (browserResult != null) access += "；浏览器复核：" + browserResult;
        return access;
    }

    public String dynamicSummary() {
        return dynamicState == null ? "未记录（旧历史或不适用）" : dynamicState;
    }
    public String recheckSourceId;
    public String previousLevel;
    public int previousStatus = -1;
    public String previousReason;
    public boolean previousDynamicFailure;
    public volatile String recheckOutcome;

    public String recheckDetails() {
        if (previousLevel == null) return null;
        return "来源历史：" + recheckSourceId + "；整改前：" + previousLevel
                + " / HTTP " + (previousStatus > 0 ? previousStatus : "未知") + "；" + previousReason
                + (previousDynamicFailure ? "；原动态扫描未完成" : "")
                + "；本次结论：" + (recheckOutcome == null ? "复查中" : recheckOutcome);
    }


    public String contentSummary() {
        if (level == Level.SKIPPED) return "未检测（已排除）";
        if (Boolean.FALSE.equals(contentDetectionEnabled)) return "未检测（本次已关闭）";
        return contentScan == null ? "未检测（未取得文本正文或旧版未记录）" : contentScan.summary();
    }

    public String contentDetails() { return contentScan == null ? contentSummary() : contentScan.details(); }

    public String resultReason() {
        return (error == null ? linkLevel().label : error)
                + (recheckOutcome == null ? "" : "；整改复查：" + recheckOutcome);
    }

    /** 兼容旧历史中仅因敏感信息命中而升级的警告，不覆盖真实访问或动态扫描警告。 */
    public Level linkLevel() {
        if (level == Level.WARN && contentScan != null && contentScan.hasFindings()
                && status >= 200 && status < 400 && accessRestriction == null
                && ("正常".equals(error) || browserNetwork && error != null && error.endsWith("；正常")))
            return Level.OK;
        return level;
    }


    /** 保留原始 HTTP 状态，浏览器确认成功后解除对应的访问问题。 */
    public void applyBrowserReview(BrowserReview review) {
        browserStatus = review.status();
        browserAccessible = review.accessible() && review.status() >= 200 && review.status() < 300;
        if (Boolean.TRUE.equals(browserAccessible) && (level == Level.WARN || level == Level.BROKEN)) level = Level.OK;
        browserFinalUrl = review.finalUrl();
        browserResult = review.detail();
        browserTitle = review.title();
        browserResponseSnippet =
                review.html() == null
                        ? null
                        : ContentScan.redact(review.html()).substring(0, Math.min(1024, ContentScan.redact(review.html()).length()));
        error =
                (Boolean.TRUE.equals(browserAccessible) ? "访问正常（浏览器复核通过）；" : "")
                         + (status > 0 ? "原始 HTTP " + status : "原始请求未取得 HTTP 响应")
                         + (httpFailure == null ? "" : "；" + httpFailure)
                        + (accessRestriction == null ? "" : "；" + accessRestriction)
                        + "；"
                        + review.detail();
    }

    /** 供历史 JSON 恢复调用，确保旧记录缺少新增字段时仍初始化集合和默认状态。 */
    public LinkRecord() { this("", "", false); }

    public LinkRecord(String url, boolean internal) {
        this("", url, internal);
    }

    public LinkRecord(String site, String url, boolean internal) {
        this.site = site == null ? "" : site;
        this.url = url;
        this.internal = internal;
    }

    /** 记录引用此链接的来源页面，并维护引用数量。 */
    public void addSource(String from) {
        if (sources.size() < MAX_SOURCES) {
            sources.add(from);
        }
        refCount.incrementAndGet();
    }

    /** 为已经保存的来源页补充浏览器首次发现链接的位置。 */
    public void addSourceLocation(String from, String location) {
        if (location != null && sources.contains(from)) sourceLocations.putIfAbsent(from, location);
    }

    public String sourceDisplay(String from) {
        String location = sourceLocations.get(from);
        return location == null ? from : from + "  [" + location + "]";
    }

    /** 保存 HTTP 响应，并根据状态和错误分类链接结果。 */
    public void apply(HttpFetcher.Response r) {
        browserAccessible = null;
        status = r.status;
        finalUrl = r.finalUrl;
        elapsedMs = r.elapsedMs;
        contentType = r.contentType;
        responseSnippet = ContentScan.redact(r.responseSnippet);
        accessRestriction = r.accessRestriction;
        server = r.server;
        httpFailure = r.error == null ? r.warning : r.error;
        if (r.error != null) {
            error = r.error;
            level = r.status <= 0 && r.retryable ? Level.WARN : Level.BROKEN;
        } else if (r.accessRestriction != null) {
            error = "HTTP " + r.status + "；" + r.accessRestriction + "，访问受限，需复核";
            level = Level.WARN;
        } else if (r.warning != null) {
            error = r.warning;
            level = Level.WARN;
        } else if (r.status >= 200 && r.status < 400) {
            error = "正常";
            level = Level.OK;
        } else {
            error = describe(r.status);
            // 401/403/429/999 多半是需要登录或反爬拦截，未必真的失效
            level =
                    (r.status == 401
                                    || r.status == 403
                                    || r.status == 412
                                    || r.status == 429
                                    || r.status == 430
                                    || r.status == 999)
                            ? Level.WARN
                            : Level.BROKEN;
        }
    }

    /** 返回链接的站内或站外类型文本。 */
    public String typeText() {
        return internal ? "站内" : "站外";
    }

    /** 将 HTTP 状态码转换为可读的原因说明。 */
    public static String describe(int code) {
        switch (code) {
            case 400:
                return "错误请求";
            case 401:
                return "需要登录认证";
            case 403:
                return "禁止访问(可能是反爬拦截)";
            case 404:
                return "页面不存在";
            case 405:
                return "请求方法不允许";
            case 412:
                return "请求前置条件未满足（可能需要浏览器验证或会话，需人工确认）";
            case 410:
                return "资源已被删除";
            case 429:
                return "请求过多(被限流)";
            case 430:
                return "非标准访问响应（可能受限，需复核）";
            case 500:
                return "服务器内部错误";
            case 502:
                return "网关错误";
            case 503:
                return "服务不可用";
            case 504:
                return "网关超时";
            case 999:
                return "被网站拒绝(反爬)";
            default:
                return "HTTP " + code;
        }
    }
}
