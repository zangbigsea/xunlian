package io.github.xunlian.model;

import com.google.gson.*;
import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.storage.ScanHistoryStore;
import java.util.*;

/**
 * 按站点及请求身份比较两次历史，仅在本次具有完整相关证据时判定异常恢复。
 *
 * @author zanghaibin
 */
public final class ScanComparison {
    private static final Gson JSON = new Gson();
    /**
     * 定义对比结果，未覆盖包含未取得足够验证证据的情况。
     * @author zanghaibin
     */
    public enum Outcome {
        NEW("新增异常"), PERSISTENT("持续异常"), RECOVERED("已恢复"), UNCOVERED("本次未覆盖 / 无法确认");
        public final String label;
        Outcome(String label) { this.label = label; }
    }
    /**
     * 保存单条匹配结果及两侧原始证据，不改变扫描快照。
     * @author zanghaibin
     */
    public record Row(Outcome outcome, String site, String url, String method, String type,
            String reason, LinkRecord before, LinkRecord after) {
        public String details() {
            return "对比结论：" + outcome.label + "\n依据：" + reason
                    + "\n\n基准结果：\n" + describe(before) + "\n\n本次结果：\n" + describe(after);
        }
    }
    /**
     * 包含明确的对比方向、覆盖说明及异常变化清单。
     * @author zanghaibin
     */
    public record Result(ScanHistoryStore.Entry baseline, ScanHistoryStore.Entry current,
            List<Row> rows, List<String> notices) {
        public long count(Outcome outcome) { return rows.stream().filter(r -> r.outcome == outcome).count(); }
    }
    /**
     * 标识匹配后的观测结果及是否存在重复身份或动态失败。
     * @author zanghaibin
     */
    private static final class Observation {
        LinkRecord record;
        boolean duplicate;
        String failure;
        Observation(LinkRecord record) { this.record = record; }
        boolean abnormal() {
            return record.level == LinkRecord.Level.BROKEN || record.level == LinkRecord.Level.WARN
                    || record.contentScan != null && record.contentScan.hasFindings() || record.hasTextFindings() || failure != null;
        }
    }
    private ScanComparison() {}

    public static Result compare(ScanHistoryStore.Entry baseline, ScanHistoryStore.Snapshot before,
            ScanHistoryStore.Entry current, ScanHistoryStore.Snapshot after) {
        if (baseline.id().equals(current.id())) throw new IllegalArgumentException("请选择两条不同的历史记录");
        Map<String, Observation> old = index(before), next = index(after);
        Set<String> keys = new TreeSet<>(old.keySet()); keys.addAll(next.keySet());
        List<Row> rows = new ArrayList<>();
        for (String key : keys) {
            Observation a = old.get(key), b = next.get(key);
            boolean wasBad = a != null && a.abnormal(), isBad = b != null && b.abnormal();
            if (!wasBad && !isBad) continue;
            Outcome outcome; String reason;
            if (a != null && a.duplicate || b != null && b.duplicate) {
                outcome = Outcome.UNCOVERED; reason = "同一站点及请求身份有多条记录，无法唯一匹配，请查看原扫描历史";
            } else if (b == null) {
                outcome = Outcome.UNCOVERED; reason = "本次未收录该请求；可能未扫描、被规则合并或未再次触发，不代表已恢复";
            } else if (notObserved(b.record)) {
                outcome = Outcome.UNCOVERED; reason = "本次未获得有效响应或接口未复现：" + b.record.resultReason();
            } else if (isBad) {
                outcome = wasBad ? Outcome.PERSISTENT : Outcome.NEW;
                reason = (wasBad ? "两次均有自动异常证据；异常类型可能变化" :
                        a == null ? "本次首次收录异常；基准未收录，不能断言此前正常" :
                        notObserved(a.record) ? "本次观测到异常；基准缺少有效响应，不能断言此前正常" : "基准无异常记录，本次出现异常")
                        + (b.failure == null ? "" : "；动态扫描未完成：" + b.failure);
            } else {
                String missing = recoveryGap(a, b);
                if (missing == null && requiresDynamic(a)) missing = dynamicConfigGap(before, after, a.record.site);
                outcome = missing == null ? Outcome.RECOVERED : Outcome.UNCOVERED;
                reason = missing == null ? "本次访问正常，且原异常涉及的内容/动态检测已有完整验证证据" : missing;
            }
            if (a != null && a.failure != null) reason += "；基准动态未完成：" + a.failure;
            LinkRecord r = b == null ? a.record : b.record;
            rows.add(new Row(outcome, r.site, r.url, method(r), r.browserNetwork ? Objects.toString(r.requestType, "网络请求") : "普通链接",
                    reason, a == null ? null : a.record, b == null ? null : b.record));
        }
        List<String> notices = new ArrayList<>();
        notices.add("仅比较两次记录中涉及异常的请求；缺失记录不能证明正常。人工判断独立展示，不参与自动恢复判定。");
        if (current.started() < baseline.started()) notices.add("本次记录早于基准：当前按所选方向比较，请确认基准与本次没有选反。");
        coverage("基准", baseline, before, notices); coverage("本次", current, after, notices);
        Map<String, Crawler.Summary> oldSites = summaries(before), newSites = summaries(after);
        Set<String> sites = new TreeSet<>(oldSites.keySet()); sites.addAll(newSites.keySet());
        for (String site : sites) {
            Crawler.Summary a = oldSites.get(site), b = newSites.get(site);
            if (a == null || b == null) { notices.add("扫描入口覆盖不同：" + site); continue; }
            if (a.config == null || b.config == null) { notices.add("配置快照缺失，无法核对检测口径：" + site); continue; }
            JsonObject ac = JSON.toJsonTree(a.config).getAsJsonObject(), bc = JSON.toJsonTree(b.config).getAsJsonObject();
            for (JsonObject config : List.of(ac, bc))
                if (config.has("textDetection") && config.get("textDetection").isJsonObject())
                    config.getAsJsonObject("textDetection").remove("encryptedApiKey");
            for (String ignored : List.of("ownerEmail", "settingsSource", "chromePath", "chromeDriverPath", "firefoxPath", "geckoDriverPath", "showBrowser")) {
                ac.remove(ignored); bc.remove(ignored);
            }
            Set<String> fields = new TreeSet<>(ac.keySet()); fields.addAll(bc.keySet());
            for (String field : fields) if (!Objects.equals(ac.get(field), bc.get(field)))
                notices.add("配置差异 [" + site + "] " + configLabel(field) + "：" + ac.get(field) + " → " + bc.get(field));
        }
        return new Result(baseline, current, List.copyOf(rows), List.copyOf(notices));
    }

    private static String configLabel(String field) {
        return switch (field) {
            case "startUrl", "startUrls" -> "扫描入口";
            case "autoProtocol" -> "自动选择协议";
            case "threads" -> "HTTP 并发数";
            case "maxDepth" -> "最大深度";
            case "maxPages" -> "解析页面上限";
            case "timeoutMs" -> "请求超时（毫秒）";
            case "delayMs" -> "请求间隔（毫秒）";
            case "checkExternal" -> "检查站外链接";
            case "checkResources" -> "检查静态资源";
            case "checkSensitiveContent" -> "敏感内容检测";
            case "includeSubdomains" -> "子域名视为站内";
            case "insecure" -> "忽略证书错误";
            case "excludes" -> "排除规则";
            case "renderMode" -> "动态渲染模式";
            case "browserCount" -> "浏览器数量";
            case "maxPaginationClicks" -> "自动翻页上限";
            case "renderWaitMs" -> "动态稳定等待（毫秒）";
            case "forceRenderPaths" -> "强制渲染路径";
            case "ignoredQueryParameters" -> "参数去重规则";
            default -> field;
        };
    }
    private static boolean notObserved(LinkRecord r) {
        return r.level == LinkRecord.Level.PENDING || r.level == LinkRecord.Level.SKIPPED || r.status < 100
                || r.recheckOutcome != null && (r.recheckOutcome.contains("未复现") || r.recheckOutcome.equals("未复查"));
    }
    private static String recoveryGap(Observation old, Observation next) {
        LinkRecord a = old.record, b = next.record;
        if (b.level != LinkRecord.Level.OK || b.status < 200 || b.status >= 400 || b.accessRestriction != null)
            return "本次没有明确的正常访问证据";
        if (b.recheckOutcome != null && b.recheckOutcome.contains("未完成")) return "本次复查未完成";
        boolean sensitive = a.contentScan != null && (a.contentScan.checked || a.contentScan.hasFindings());
        if (sensitive && (Boolean.FALSE.equals(b.contentDetectionEnabled) || b.contentScan == null
                || !b.contentScan.checked || b.contentScan.partial || b.contentScan.hasFindings()))
            return "原记录涉及内容检测，本次未完整检测正文，不能确认恢复";
        boolean dynamicRequired = requiresDynamic(old);
        if (a.textScan != null && (a.textScan.checked || a.hasTextFindings())
                && (Boolean.FALSE.equals(b.textDetectionEnabled) || b.textScan == null || !b.textScan.completeFor(a.textScan)))
            return "原记录涉及错敏词检测，本次覆盖不足或检测规则变化，不能确认恢复";
        if (dynamicRequired && !completedDynamic(b.dynamicState)) return "原记录涉及动态页面，本次未取得完整动态检测证据";
        String state = Objects.toString(b.dynamicState, "");
        if (state.contains("未完成") || state.startsWith("等待") || state.startsWith("正在") || state.equals("待判断"))
            return "本次动态检测尚未完成";
        if (b.contentScan != null && b.contentScan.partial) return "本次内容检测不完整";
        if (b.textScan != null && b.textScan.partial) return "本次错敏词检测不完整";
        return null;
    }
    private static boolean requiresDynamic(Observation old) {
        String state = Objects.toString(old.record.dynamicState, "");
        return old.failure != null || old.record.previousDynamicFailure || completedDynamic(state)
                || state.contains("未完成") || state.startsWith("等待") || state.startsWith("正在");
    }
    private static String dynamicConfigGap(ScanHistoryStore.Snapshot before, ScanHistoryStore.Snapshot after, String site) {
        var old = before.summaries().stream().filter(s -> Objects.equals(s.site, site)).toList();
        var next = after.summaries().stream().filter(s -> Objects.equals(s.site, site)).toList();
        if (old.size() != 1 || next.size() != 1 || old.get(0).config == null || next.get(0).config == null)
            return "动态检测配置缺失或站点有多个入口，无法核对原动态覆盖范围";
        var a = old.get(0).config; var b = next.get(0).config;
        if (a.maxPaginationClicks != b.maxPaginationClicks || a.renderMode != b.renderMode
                || a.renderWaitMs != b.renderWaitMs || !Objects.equals(a.forceRenderPaths, b.forceRenderPaths)
                || !Objects.equals(a.ignoredQueryParameters, b.ignoredQueryParameters))
            return "动态扫描/翻页/去重配置不同，无法直接确认原范围已恢复";
        return null;
    }
    private static boolean completedDynamic(String state) {
        return "在本次范围内完成".equals(state) || state != null && state.startsWith("浏览器复核完成");
    }
    private static String method(LinkRecord r) { return Objects.toString(r.requestMethod, "GET").toUpperCase(Locale.ROOT); }
    private static String key(LinkRecord r) {
        return JSON.toJson(List.of(r.site, r.url, r.browserNetwork, method(r), Objects.toString(r.requestType, "")));
    }
    private static Map<String, Observation> index(ScanHistoryStore.Snapshot snapshot) {
        Map<String, Observation> index = new HashMap<>();
        for (LinkRecord r : snapshot.records()) {
            Observation previous = index.putIfAbsent(key(r), new Observation(r));
            if (previous != null) {
                previous.duplicate = true;
                if (new Observation(r).abnormal()) previous.record = r;
            }
        }
        for (Crawler.Summary s : snapshot.summaries()) if (s.renderFailures != null) {
            for (var failed : s.renderFailures.entrySet()) {
                LinkRecord synthetic = new LinkRecord(Objects.toString(s.site, ""), failed.getKey(), true);
                synthetic.level = LinkRecord.Level.WARN; synthetic.error = "动态扫描未完成：" + failed.getValue();
                Observation observation = index.computeIfAbsent(key(synthetic), k -> new Observation(synthetic));
                observation.failure = failed.getValue();
            }
        }
        return index;
    }
    private static Map<String, Crawler.Summary> summaries(ScanHistoryStore.Snapshot snapshot) {
        Map<String, Crawler.Summary> result = new TreeMap<>();
        for (Crawler.Summary s : snapshot.summaries()) result.put(Objects.toString(s.startUrl, Objects.toString(s.site, "未知站点")), s);
        return result;
    }
    private static void coverage(String label, ScanHistoryStore.Entry entry, ScanHistoryStore.Snapshot snapshot, List<String> notes) {
        notes.add(label + "：" + entry.state() + "；保存链接 " + snapshot.records().size() + " 条；已检查 " + entry.checked()
                + "；动态未完成 " + snapshot.summaries().stream().mapToInt(s -> s.renderFailures == null ? 0 : s.renderFailures.size()).sum() + " 页");
        if (!"已完成".equals(entry.state()) || snapshot.summaries().stream().anyMatch(s -> !s.finished || s.stopped || s.pending > 0))
            notes.add(label + "不是完整扫描结果，请结合未覆盖项评估；已验证的单条结果仍可参与对比。");
        if (snapshot.summaries().stream().anyMatch(s -> s.recheckSourceId != null)) notes.add(label + "为异常复查，仅覆盖选定目标，不是全站扫描。");
    }
    public static String describe(LinkRecord r) {
        if (r == null) return "未收录";
        return "地址：" + r.url + "\n请求：" + method(r) + (r.browserNetwork ? " / " + r.requestType : " / 普通链接")
                + "\n" + r.level.label + " / HTTP " + r.status + "；" + r.resultReason()
                + "\n访问：" + r.accessSummary() + "\n动态：" + r.dynamicSummary()
                + "\n内容：" + r.contentDetails() + "\n人工处理：" + r.manualDetails()
                + "\n来源：" + String.join("\n", new TreeSet<>(r.sources));
    }
}
