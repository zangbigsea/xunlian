package io.github.xunlian.report;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.util.UrlUtil;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * 将链接检查结果导出为 CSV 和支持单站、多站汇总的独立 HTML 报告。
 *
 * @author zanghaibin
 */
public final class ReportExporter {

    private static final int CSV_MAX_SOURCES = 100;

    /** 模板中的数据占位标记，占位符后紧跟 null，替换时整体写入 JSON 数据。 */
    private static final String DATA_PLACEHOLDER = "/*__DATA__*/";

    private ReportExporter() {}

    private static List<LinkRecord> sorted(List<LinkRecord> issues) {
        List<LinkRecord> list = new ArrayList<>(issues);
        list.sort(
                Comparator.comparing((LinkRecord r) -> r.level == LinkRecord.Level.BROKEN ? 0 : 1)
                        .thenComparing(r -> r.site == null ? "" : r.site)
                        .thenComparing(r -> r.internal ? 0 : 1)
                        .thenComparing(r -> -r.refCount.get())
                        .thenComparing(r -> r.url));
        return list;
    }

    // ------------------------------------------------------------ CSV

    /** 将指定链接记录及其诊断信息写入 UTF-8 CSV 文件。 */
    public static void exportCsv(File file, List<LinkRecord> issues) throws IOException {
        try (Writer w =
                new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            w.write('\uFEFF'); // BOM，让 Excel 正确识别 UTF-8 中文
            w.write(
                    "所属站点,级别,状态码,原因,链接地址,类型,最终地址,引用页面数,来源页面,浏览器状态码,浏览器最终地址,浏览器复核结果,Content-Type,排除原因,访问验证证据,响应摘要,请求方式,请求类型,浏览器网络请求,内容检测结果,内容检测明细,整改复查结论,整改前级别,整改前状态码,整改前原因,来源历史,访问检测,动态扫描,规则合并地址,人工处理状态,人工处理明细,错敏词检测覆盖,错敏词问题明细\r\n");
            for (LinkRecord r : sorted(issues)) {
                StringBuilder src = new StringBuilder();
                int i = 0;
                for (String s : r.sources) {
                    if (i++ >= CSV_MAX_SOURCES) {
                        src.append("\n...（共 ").append(r.refCount.get()).append(" 个页面）");
                        break;
                    }
                    if (src.length() > 0) {
                        src.append('\n');
                    }
                    src.append(r.sourceDisplay(s));
                }
                w.write(
                        csv(r.site)
                                + ","
                                + csv(r.linkLevel().label)
                                + ","
                                + csv(r.status > 0 ? String.valueOf(r.status) : "")
                                + ","
                                + csv(r.resultReason())
                                + ","
                                + csv(r.url)
                                + ","
                                + csv(r.typeText())
                                + ","
                                + csv(
                                        r.finalUrl != null && !r.finalUrl.equals(r.url)
                                                ? r.finalUrl
                                                : "")
                                + ","
                                + r.refCount.get()
                                + ","
                                + csv(src.toString())
                                + ","
                                + csv(r.browserStatus > 0 ? String.valueOf(r.browserStatus) : "")
                                + ","
                                + csv(r.browserFinalUrl)
                                + ","
                                + csv(r.browserResult)
                                + ","
                                + csv(r.contentType)
                                + ","
                                + csv(r.excludedReason)
                                + ","
                                + csv(r.accessRestriction)
                                + ","
                                + csv(r.responseSnippet)
                                + ","
                                + csv(r.requestMethod)
                                + ","
                                + csv(r.requestType)
                                + ","
                                + r.browserNetwork
                                + "," + csv(r.contentSummary())
                                + "," + csv(r.contentDetails())
                                + "," + csv(r.recheckOutcome)
                                + "," + csv(r.previousLevel)
                                + "," + csv(r.previousStatus > 0 ? String.valueOf(r.previousStatus) : "")
                                + "," + csv(r.previousReason)
                                + "," + csv(r.recheckSourceId)
                                + "," + csv(r.accessSummary())
                                + "," + csv(r.dynamicSummary())
                                + "," + csv(String.join("\n", r.urlAliases))
                                + "," + csv(r.manualSummary()) + "," + csv(r.manualDetails())
                                + "," + csv(r.textSummary()) + "," + csv(new com.google.gson.Gson().toJson(
                                        r.textScan == null ? List.of() : r.textScan.findings()))
                                + "\r\n");
            }
        }
    }

    private static String csv(String s) {
        if (s == null) {
            return "";
        }
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    private static String textFindings(LinkRecord record) {
        com.google.gson.JsonArray findings = new com.google.gson.JsonArray();
        if (record.textScan != null) synchronized (record.textScan) {
            for (var finding : record.textScan.findings()) {
                var json = new com.google.gson.Gson().toJsonTree(finding).getAsJsonObject();
                json.addProperty("categoryLabel", io.github.xunlian.text.WordDictionary.displayCode(finding.category()));
                json.addProperty("severityLabel", io.github.xunlian.text.WordDictionary.displayCode(finding.severity()));
                json.add("locations", new com.google.gson.Gson().toJsonTree(record.textScan.locations(finding)));
                json.addProperty("review", record.textScan.review(finding)); findings.add(json);
            }
        }
        return new com.google.gson.Gson().toJson(findings);
    }

    /**
     * 保存单条敏感信息命中的导出快照，仅携带脱敏证据。
     *
     * @author zanghaibin
     */
    public record SensitiveRow(String site, String url, String type, String evidence, String coverage) {}

    public static void exportSensitiveCsv(File file, List<SensitiveRow> rows) throws IOException {
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            writer.write('\uFEFF');
            writer.write("所属站点,所在页面/资源,信息类型,脱敏证据及来源,检测覆盖情况\r\n");
            for (SensitiveRow row : rows)
                writer.write(csv(row.site()) + "," + csv(row.url()) + "," + csv(row.type()) + ","
                        + csv(row.evidence()) + "," + csv(row.coverage()) + "\r\n");
        }
    }

    // ------------------------------------------------------------ HTML

    /** 为单个站点导出包含问题链接的 HTML 报告。 */
    public static void exportHtml(File file, List<LinkRecord> issues, Crawler.Summary sum)
            throws IOException {
        exportHtml(file, issues, Collections.singletonList(sum));
    }

    /** 为多个站点导出包含问题链接的汇总 HTML 报告。 */
    public static void exportHtml(File file, List<LinkRecord> issues, List<Crawler.Summary> sites)
            throws IOException {
        exportHtml(file, issues, sites, issues, false);
    }

    /** 导出多站点报告，并包含所有发现的链接以供完整审计。 */
    public static void exportHtml(
            File file,
            List<LinkRecord> issues,
            List<Crawler.Summary> sites,
            List<LinkRecord> records)
            throws IOException {
        exportHtml(file, issues, sites, records, true);
    }

    private static void exportHtml(
            File file,
            List<LinkRecord> issues,
            List<Crawler.Summary> sites,
            List<LinkRecord> records,
            boolean inventoryComplete)
            throws IOException {
        String template = loadTemplate();
        StringBuilder json = new StringBuilder(64 * 1024);
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");

        var countsBySite = new HashMap<String, int[]>();
        if (inventoryComplete) {
            for (LinkRecord record : records) {
                var level = record.linkLevel();
                if (level == LinkRecord.Level.BROKEN || level == LinkRecord.Level.WARN) {
                    int[] counts = countsBySite.computeIfAbsent(record.site, ignored -> new int[2]);
                    counts[level == LinkRecord.Level.BROKEN ? 0 : 1]++;
                }
            }
        }
        int[] emptyCounts = new int[2];

        long minStart = Long.MAX_VALUE;
        long totalDuration = 0;
        int discovered = 0, checked = 0, pages = 0, rendered = 0, broken = 0, warn = 0;
        boolean allFinished = true;
        boolean anyStopped = false;
        boolean anyIncomplete = sites.stream().anyMatch(s -> !s.renderFailures.isEmpty());
        for (Crawler.Summary s : sites) {
            if (s.startTime > 0 && s.startTime < minStart) {
                minStart = s.startTime;
            }
            totalDuration += s.durationMs;
            discovered += s.discovered;
            checked += s.checked;
            pages += s.pagesParsed;
            rendered += s.renderedPages;
            broken += s.broken;
            warn += s.warn;
            if (!s.finished) {
                allFinished = false;
            }
            if (s.stopped) {
                anyStopped = true;
            }
        }
        // 旧快照的 warn 曾包含敏感命中；导出时按独立访问结论重新统计，不修改历史原始记录。
        if (inventoryComplete) {
            broken = 0;
            warn = 0;
            for (int[] counts : countsBySite.values()) {
                broken += counts[0];
                warn += counts[1];
            }
        }
        String startTitle =
                sites.size() == 1 ? sites.get(0).startUrl : ("共 " + sites.size() + " 个站点批量检测");
        String stateText =
                allFinished
                        ? (anyStopped ? "部分或全部已手动停止" : anyIncomplete ? "部分完成（动态扫描未完成）" : "全部已完成")
                        : sites.stream().anyMatch(s -> s.paused) ? "已暂停（报告为断点时的中间结果）"
                        : anyStopped && sites.stream().allMatch(s -> s.finished || s.stopped)
                                ? "部分或全部已手动停止" : "进行中（报告为中间结果）";

        json.append("{\"summary\":{")
                .append("\"startUrl\":")
                .append(js(startTitle))
                .append(",\"siteCount\":")
                .append(sites.size())
                .append(",\"startTime\":")
                .append(js(minStart < Long.MAX_VALUE ? fmt.format(new Date(minStart)) : ""))
                .append(",\"reportTime\":")
                .append(js(fmt.format(new Date())))
                .append(",\"duration\":")
                .append(js(formatDuration(totalDuration)))
                .append(",\"discovered\":")
                .append(discovered)
                .append(",\"checked\":")
                .append(checked)
                .append(",\"pages\":")
                .append(pages)
                .append(",\"rendered\":")
                .append(rendered)
                .append(",\"broken\":")
                .append(broken)
                .append(",\"warn\":")
                .append(warn)
                .append(",\"state\":")
                .append(js(stateText))
                .append("},\"inventoryComplete\":")
                .append(inventoryComplete)
                .append(",\"sites\":[");
        boolean firstSite = true;
        for (Crawler.Summary s : sites) {
            int[] counts = countsBySite.getOrDefault(s.site != null ? s.site : UrlUtil.hostOf(s.startUrl), emptyCounts);
            if (!firstSite) {
                json.append(',');
            }
            firstSite = false;
            String st =
                    s.finished
                            ? (s.stopped
                                    ? "已停止"
                                    : !s.renderFailures.isEmpty() ? "部分完成（动态扫描未完成）" : "已完成")
                            : s.startTime == 0 ? (s.stopped ? "未执行（任务已停止）" : "未开始")
                            : s.paused ? "已暂停" : "检查中";
            json.append("{\"site\":")
                    .append(js(s.site != null ? s.site : UrlUtil.hostOf(s.startUrl)))
                    .append(",\"startUrl\":")
                    .append(js(s.startUrl))
                    .append(",\"protocolSelection\":")
                    .append(js(s.protocolSelection))
                    .append(",\"ownerEmail\":")
                    .append(js(s.ownerEmail == null ? "" : s.ownerEmail))
                    .append(",\"discovered\":")
                    .append(s.discovered)
                    .append(",\"checked\":")
                    .append(s.checked)
                    .append(",\"excluded\":")
                    .append(s.excluded)
                    .append(",\"pages\":")
                    .append(s.pagesParsed)
                    .append(",\"rendered\":")
                    .append(s.renderedPages)
                    .append(",\"renderRequested\":")
                    .append(s.renderRequested)
                    .append(",\"renderFailures\":{");
            boolean firstFailure = true;
            for (var failure : new java.util.TreeMap<>(s.renderFailures).entrySet()) {
                if (!firstFailure) json.append(',');
                firstFailure = false;
                json.append(js(failure.getKey())).append(':').append(js(failure.getValue()));
            }
            json.append('}').append(",\"renderResults\":{");
            boolean firstResult = true;
            for (var result : new java.util.TreeMap<>(s.renderResults).entrySet()) {
                if (!firstResult) json.append(',');
                firstResult = false;
                json.append(js(result.getKey())).append(':').append(js(result.getValue()));
            }
            json.append('}').append(",\"timingAvailable\":").append(s.timingAvailable)
                    .append(",\"httpMs\":").append(s.httpMs)
                    .append(",\"retryWaitMs\":").append(s.retryWaitMs)
                    .append(",\"retries\":").append(s.retries)
                    .append(",\"browserMs\":").append(s.browserMs)
                    .append(",\"textMs\":").append(s.textMs)
                    .append(",\"textActive\":").append(s.textActive)
                    .append(",\"textQueued\":").append(s.textQueued)
                    .append(",\"navigationMs\":").append(s.navigationMs)
                    .append(",\"initialWaitMs\":").append(s.initialWaitMs)
                    .append(",\"interactionMs\":").append(s.interactionMs)
                    .append(",\"slowPages\":{");
            boolean firstSlow = true;
            for (var entry : s.slowPages.entrySet()) {
                if (!firstSlow) json.append(',');
                firstSlow = false;
                json.append(js(entry.getKey())).append(':').append(entry.getValue());
            }
            json.append('}')
                    .append(",\"httpQueued\":")
                    .append(s.httpQueued)
                    .append(",\"httpActive\":")
                    .append(s.httpActive)
                    .append(",\"browserQueued\":")
                    .append(s.browserQueued)
                    .append(",\"browserActive\":")
                    .append(s.browserActive)
                    .append(",\"broken\":")
                    .append(inventoryComplete ? counts[0] : s.broken)
                    .append(",\"warn\":")
                    .append(inventoryComplete ? counts[1] : s.warn)
                    .append(",\"duration\":")
                    .append(js(formatDuration(s.durationMs)))
                    .append(",\"state\":")
                    .append(js(st))
                    .append(",\"recheckSourceId\":").append(js(s.recheckSourceId))
                    .append(",\"recheckTargets\":").append(s.recheckTargets)
                    .append(",\"recheckRecovered\":").append(s.recheckRecovered)
                    .append(",\"recheckRemaining\":").append(s.recheckRemaining)
                    .append(",\"recheckUnverified\":").append(s.recheckUnverified)
                    .append(",\"config\":")
                    .append(configJson(s.config))
                    .append("}");
        }
        List<LinkRecord> inventory = sorted(records);
        List<LinkRecord> sortedIssues = issues == records ? inventory : sorted(issues);
        var indices = new IdentityHashMap<LinkRecord, Integer>();
        for (int i = 0; i < inventory.size(); i++) indices.put(inventory.get(i), i);
        int start = template.indexOf(DATA_PLACEHOLDER);
        int end = start + DATA_PLACEHOLDER.length();
        while (end < template.length() && Character.isWhitespace(template.charAt(end))) end++;
        if (template.startsWith("null", end)) end += 4;

        Path destination = file.toPath().toAbsolutePath();
        Path temporary = Files.createTempFile(destination.getParent(), ".xunlian-report-", ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                writer.write(template, 0, start);
                writer.append(json);
                json.setLength(0);
                writer.write("],\"issues\":[");
                boolean first = true;
                for (LinkRecord issue : sortedIssues) {
                    if (!first) writer.write(',');
                    first = false;
                    Integer index = indices.get(issue);
                    if (index != null) writer.write(index.toString());
                    else writeRecord(writer, json, issue);
                }
                writer.write("],\"records\":[");
                first = true;
                for (LinkRecord record : inventory) {
                    if (!first) writer.write(',');
                    first = false;
                    writeRecord(writer, json, record);
                }
                writer.write("]}");
                writer.write(template, end, template.length() - end);
            }
            Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void writeRecord(Writer writer, StringBuilder json, LinkRecord r) throws IOException {
        json.append("{\"site\":")
                .append(js(r.site))
                .append(",\"l\":")
                .append(js(r.linkLevel().label))
                .append(",\"s\":")
                .append(r.status > 0 ? String.valueOf(r.status) : "null")
                .append(",\"r\":")
                .append(js(r.resultReason()))
                .append(",\"u\":")
                .append(js(r.url))
                .append(",\"t\":")
                .append(js(r.typeText()))
                .append(",\"requestMethod\":")
                .append(js(r.requestMethod))
                .append(",\"requestType\":")
                .append(js(r.requestType))
                .append(",\"browserNetwork\":")
                .append(r.browserNetwork)
                .append(",\"f\":")
                .append(js(r.finalUrl != null && !r.finalUrl.equals(r.url) ? r.finalUrl : ""))
                .append(",\"n\":")
                .append(r.refCount.get())
                .append(",\"src\":[");
        boolean f2 = true;
        for (String s : r.sources) {
            if (!f2) {
                json.append(',');
            }
            f2 = false;
            json.append(js(s));
        }
        json.append("]")
                .append(",\"sourceLocations\":{");
        boolean firstLocation = true;
        for (var location : r.sourceLocations.entrySet()) {
            if (!firstLocation) json.append(',');
            firstLocation = false;
            json.append(js(location.getKey())).append(':').append(js(location.getValue()));
        }
        json.append("}")
                .append(",\"browserAccessible\":")
                .append(Boolean.TRUE.equals(r.browserAccessible))
                .append(",\"browserStatus\":")
                .append(r.browserStatus > 0 ? r.browserStatus : "null")
                .append(",\"browserFinalUrl\":")
                .append(js(r.browserFinalUrl))
                .append(",\"browserResult\":")
                .append(js(r.browserResult))
                .append(",\"browserTitle\":")
                .append(js(r.browserTitle))
                .append(",\"browserResponseSnippet\":")
                .append(js(r.browserResponseSnippet))
                .append(",\"contentType\":")
                .append(js(r.contentType))
                .append(",\"excludedReason\":")
                .append(js(r.excludedReason))
                .append(",\"accessRestriction\":")
                .append(js(r.accessRestriction))
                .append(",\"responseSnippet\":")
                .append(js(r.responseSnippet))
                .append(",\"contentScan\":")
                .append(js(r.contentDetails()))
                .append(",\"contentChecked\":").append(r.contentScan != null && r.contentScan.checked)
                .append(",\"contentPartial\":").append(r.contentScan != null && r.contentScan.partial)
                .append(",\"contentEnabled\":").append(r.contentDetectionEnabled)
                .append(",\"contentFindings\":").append(new com.google.gson.Gson().toJson(
                        r.contentScan == null ? List.of() : r.contentScan.findings()))
                .append(",\"textSummary\":").append(js(r.textSummary()))
                .append(",\"textFindings\":").append(textFindings(r))
                .append(",\"accessSummary\":").append(js(r.accessSummary()))
                .append(",\"dynamicSummary\":").append(js(r.dynamicSummary()))
                .append(",\"urlAliases\":").append(js(String.join("\n", r.urlAliases)))
                .append(",\"manualSummary\":").append(js(r.manualSummary()))
                .append(",\"manualReview\":").append(js(r.manualDetails()))
                .append(",\"recheck\":")
                .append(js(r.recheckDetails()))
                .append(",\"server\":")
                .append(js(r.server))
                .append(",\"depth\":")
                .append(r.depth)
                .append("}");
        writer.append(json);
        json.setLength(0);
    }

    private static String configJson(CrawlConfig c) {
        if (c == null) return "null";
        StringBuilder value = new StringBuilder("{");
        value.append("\"autoProtocol\":").append(c.autoProtocol);
        value.append(",\"threads\":").append(c.threads);
        value.append(",\"maxDepth\":").append(c.maxDepth);
        value.append(",\"maxPages\":").append(c.maxPages);
        value.append(",\"timeoutMs\":").append(c.timeoutMs);
        value.append(",\"delayMs\":").append(c.delayMs);
        value.append(",\"checkExternal\":").append(c.checkExternal);
        value.append(",\"checkResources\":").append(c.checkResources);
        value.append(",\"checkSensitiveContent\":").append(c.checkSensitiveContent);
        var textConfig = new com.google.gson.Gson().toJsonTree(c.textDetection).getAsJsonObject();
        textConfig.remove("encryptedApiKey");
        value.append(",\"textDetection\":").append(textConfig);
        value.append(",\"includeSubdomains\":").append(c.includeSubdomains);
        value.append(",\"insecure\":").append(c.insecure);
        value.append(",\"browserCount\":").append(c.browserCount);
        value.append(",\"maxPaginationClicks\":").append(c.maxPaginationClicks);
        value.append(",\"renderWaitMs\":").append(c.renderWaitMs);
        value.append(",\"showBrowser\":").append(c.showBrowser);
        value.append(",\"renderMode\":").append(js(c.renderMode.name()));
        value.append(",\"excludes\":").append(js(c.excludes));
        value.append(",\"settingsSource\":").append(js(c.settingsSource));
        value.append(",\"forceRenderPaths\":").append(js(c.forceRenderPaths));
        value.append(",\"ignoredQueryParameters\":").append(js(c.ignoredQueryParameters));
        value.append(",\"firefoxPath\":").append(js(c.firefoxPath));
        value.append(",\"geckoDriverPath\":").append(js(c.geckoDriverPath));
        value.append(",\"chromePath\":").append(js(c.chromePath));
        value.append(",\"chromeDriverPath\":").append(js(c.chromeDriverPath));
        return value.append("}").toString();
    }

    /** 将毫秒时长格式化为小时、分钟和秒。 */
    public static String formatDuration(long ms) {
        long s = ms / 1000;
        return String.format("%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
    }

    private static String loadTemplate() throws IOException {
        try (InputStream in = ReportExporter.class.getResourceAsStream("/report-template.html")) {
            if (in == null) {
                throw new IOException("找不到报告模板 report-template.html");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            String template = new String(out.toByteArray(), StandardCharsets.UTF_8);
            if (!template.contains(DATA_PLACEHOLDER)) {
                throw new IOException("报告模板缺少数据占位符，请重新构建程序");
            }
            return template;
        } catch (java.util.zip.ZipException ex) {
            throw new IOException(
                    "程序 JAR 无法读取，可能在运行期间被重新打包覆盖。" + "请先尝试导出 CSV 保存结果，然后关闭程序，使用 run.bat 重新启动。", ex);
        }
    }

    /** 转成 JSON 字符串字面量（同时防止 &lt;/script&gt; 截断） */
    private static String js(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                case '<':
                    sb.append("\\u003c");
                    break;
                case '>':
                    sb.append("\\u003e");
                    break;
                case '&':
                    sb.append("\\u0026");
                    break;
                case '\u2028':
                    sb.append("\\u2028");
                    break;
                case '\u2029':
                    sb.append("\\u2029");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.append('"').toString();
    }
}
