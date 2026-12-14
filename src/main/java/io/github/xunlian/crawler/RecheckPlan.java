package io.github.xunlian.crawler;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.storage.ScanHistoryStore;
import io.github.xunlian.util.UrlUtil;
import java.util.*;

/**
 * 从已完成结果生成有界异常复查计划，复用原配置并为浏览器接口选择来源页，不重放请求。
 *
 * @author zanghaibin
 */
public final class RecheckPlan {
    public final String sourceId;
    public final String sourceName;
    public final List<SitePlan> sites;

    private RecheckPlan(String sourceId, String sourceName, List<SitePlan> sites) {
        this.sourceId = sourceId;
        this.sourceName = sourceName;
        this.sites = List.copyOf(sites);
    }

    /**
     * 保存单个站点的目标、访问入口及动态失败范围，禁止扩展至其他链接。
     *
     * @author zanghaibin
     */
    public static final class SitePlan {
        public final CrawlConfig config;
        public final List<LinkRecord> targets;
        public final Set<String> pages;
        public final Set<String> failedPages;
        public final String sourceId;
        private final Map<String, LinkRecord> byKey;
        private final Map<String, Set<String>> networksByPage = new LinkedHashMap<>();

        private SitePlan(CrawlConfig original, List<LinkRecord> targets, Set<String> failures, String sourceId) {
            this.config = original.copyForSite(original.startUrl);
            this.targets = List.copyOf(targets);
            this.failedPages = Set.copyOf(failures);
            this.sourceId = sourceId;
            this.byKey = new LinkedHashMap<>();
            Set<String> seeds = new LinkedHashSet<>();
            boolean needsBrowser = !failures.isEmpty();
            for (LinkRecord r : targets) {
                byKey.put(key(r), r);
                if (r.browserNetwork) {
                    needsBrowser = true;
                    // 选择一条已有来源页，未复现时明确保留人工确认，不猜测或重放接口。
                    r.sources.stream().filter(u -> UrlUtil.normalize(u) != null).sorted().findFirst().ifPresent(source -> {
                        seeds.add(source);
                        networksByPage.computeIfAbsent(source, key -> new LinkedHashSet<>()).add(key(r));
                    });
                } else {
                    seeds.add(r.url);
                    needsBrowser |= r.browserResult != null && !r.browserResult.contains("动态渲染已关闭");
                    needsBrowser |= r.hasTextFindings() && (r.textScan.stages.contains("dynamic") || r.textScan.stages.contains("review"));
                }
            }
            seeds.addAll(failures);
            pages = Collections.unmodifiableSet(seeds);
            config.autoProtocol = false;
            config.maxPages = 0;
            config.maxDepth = 0;
            config.checkExternal = true;
            if (needsBrowser) config.renderMode = CrawlConfig.RenderMode.ALL;
        }

        public LinkRecord previous(LinkRecord current) { return byKey.get(key(current)); }
        public boolean acceptsNetwork(String url, String method, String type) {
            return byKey.containsKey(networkKey(url, method, type));
        }
        public java.util.function.Predicate<List<io.github.xunlian.browser.BrowserNetworkRequest>> completionForPage(String page) {
            Set<String> required = networksByPage.get(page);
            if (required == null || failedPages.contains(page) || byKey.containsKey("PAGE\0" + page)) return null;
            return requests -> {
                Set<String> complete = new HashSet<>();
                for (var request : requests) {
                    String key = networkKey(request.url(), request.method(), request.type());
                    LinkRecord old = byKey.get(key);
                    if (!request.completed() || old == null) continue;
                    boolean sensitive = old.contentScan != null && old.contentScan.hasFindings();
                    if (!sensitive || (request.contentScan() != null && request.contentScan().checked && !request.contentScan().partial))
                        complete.add(key);
                }
                return complete.containsAll(required);
            };
        }

        public void annotate(LinkRecord record) {
            LinkRecord previous = previous(record);
            record.recheckSourceId = sourceId;
            if (previous == null) {
                record.recheckOutcome = "来源页（仅用于触发接口）";
                return;
            }
            record.previousLevel = previous.level.label;
            record.previousStatus = previous.status;
            record.previousReason = previous.resultReason();
            record.previousDynamicFailure = failedPages.contains(previous.url);
            for (String source : previous.sources) record.addSource(source);
        }
    }

    static SitePlan restoreSite(CrawlConfig config, List<LinkRecord> targets, Set<String> failures, String source) {
        return new SitePlan(config, targets, failures == null ? Set.of() : failures, source);
    }

    public static String key(LinkRecord r) {
        return r.browserNetwork ? networkKey(r.url, r.requestMethod, r.requestType) : "PAGE\0" + r.url;
    }
    private static String networkKey(String url, String method, String type) {
        return "NETWORK\0" + Objects.toString(type, "") + "\0" + Objects.toString(method, "") + "\0" + url;
    }

    public int targetCount() { return sites.stream().mapToInt(s -> s.targets.size()).sum(); }
    public int pageCount() { return sites.stream().mapToInt(s -> s.pages.size()).sum(); }
    public long networkCount() { return sites.stream().flatMap(s -> s.targets.stream()).filter(r -> r.browserNetwork).count(); }
    public SitePlan forStartUrl(String url) {
        return sites.stream().filter(s -> s.config.startUrl.equals(url)).findFirst().orElseThrow();
    }

    public static RecheckPlan create(ScanHistoryStore.Snapshot snapshot, String sourceId, String sourceName,
            boolean broken, boolean warnings, boolean incomplete, boolean skipBrowserConfirmed) {
        List<SitePlan> plans = new ArrayList<>();
        for (Crawler.Summary summary : snapshot.summaries()) {
            String site = summary.site == null ? UrlUtil.hostOf(summary.startUrl) : summary.site;
            Map<String, LinkRecord> targets = new LinkedHashMap<>();
            for (LinkRecord r : snapshot.records()) {
                if (!Objects.equals(site, r.site)) continue;
                boolean selected = (broken && r.level == LinkRecord.Level.BROKEN)
                        || (warnings && (r.level == LinkRecord.Level.WARN
                                || r.hasTextFindings() || r.contentScan != null && r.contentScan.hasFindings()));
                boolean confirmed = r.browserResult != null && r.browserResult.startsWith("浏览器可访问")
                        && !r.hasTextFindings() && (r.contentScan == null || !r.contentScan.hasFindings());
                if (selected && !(skipBrowserConfirmed && r.level == LinkRecord.Level.WARN && confirmed))
                    targets.putIfAbsent(key(r), r);
            }
            Set<String> failed = new LinkedHashSet<>();
            if (incomplete && summary.renderFailures != null) {
                for (String url : summary.renderFailures.keySet()) {
                    LinkRecord previous = snapshot.records().stream().filter(r -> !r.browserNetwork
                            && Objects.equals(site, r.site) && r.url.equals(url)).findFirst().orElse(null);
                    if (previous == null) {
                        previous = new LinkRecord(site, url, UrlUtil.sameSite(UrlUtil.hostOf(url), site));
                        previous.level = LinkRecord.Level.WARN;
                        previous.error = summary.renderFailures.get(url);
                    }
                    targets.putIfAbsent(key(previous), previous);
                    failed.add(url);
                }
            }
            if (!targets.isEmpty()) {
                CrawlConfig config = summary.config == null ? new CrawlConfig() : summary.config;
                config = config.copyForSite(summary.startUrl);
                plans.add(new SitePlan(config, new ArrayList<>(targets.values()), failed, sourceId));
            }
        }
        return new RecheckPlan(sourceId, sourceName, plans);
    }
}
