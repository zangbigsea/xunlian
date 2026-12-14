package io.github.xunlian.model;

import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * 保存独立于自动检测结果的人工判断，并在有效期或证据变化时要求重新确认。
 *
 * @author zanghaibin
 */
public final class ManualReview {
    public String key, runId, decision, note, evidence, site, url, method;
    public long updatedAt, expiresAt;
    public boolean revoked;

    public static String key(LinkRecord r) {
        return hash(new Gson().toJson(List.of(r.site, r.url, r.browserNetwork,
                Objects.toString(r.requestMethod, "GET").toUpperCase(Locale.ROOT),
                Objects.toString(r.requestType, ""))));
    }

    public static String evidence(LinkRecord r) {
        // 不采用耗时、引用数、整改结论等会自然变化的运行信息。
        List<Object> values = new ArrayList<>(Arrays.asList(r.level, r.status, r.error,
                r.finalUrl, r.browserStatus, r.browserFinalUrl, r.browserResult,
                r.accessRestriction, r.dynamicState, r.contentDetectionEnabled, r.contentType,
                r.responseSnippet, r.browserResponseSnippet));
        if (r.contentScan != null) synchronized (r.contentScan) {
            values.add(r.contentScan.summary());
            values.add(new TreeMap<>(r.contentScan.identities));
            values.add(new TreeMap<>(r.contentScan.phones));
        }
        if (r.textDetectionEnabled != null) values.add(r.textDetectionEnabled);
        if (r.textScan != null) synchronized (r.textScan) {
            values.add(r.textScan.policy);
            values.add(r.textScan.summary());
            values.add(new TreeSet<>(r.textScan.snapshots));
            values.add(r.textScan.findings());
        }
        return hash(new Gson().toJson(values));
    }

    public String status(LinkRecord record, long now) {
        if (revoked) return "已撤销，待确认";
        if (expiresAt > 0 && now >= expiresAt) return "已过期，待确认";
        if (!Objects.equals(evidence, evidence(record))) return "证据变化，需重新确认";
        return decision;
    }

    public String details(LinkRecord record) {
        return status(record, System.currentTimeMillis()) + "；原判断：" + decision
                + "；范围：" + (runId.isEmpty() ? "同站点、同链接及请求方式的后续扫描" : "仅本次扫描")
                + "；记录时间：" + time(updatedAt)
                + "；有效期：" + (expiresAt == 0 ? "长期（证据变化即失效）" : time(expiresAt))
                + "；备注：" + note;
    }

    private static String time(long value) {
        return java.time.Instant.ofEpochMilli(value).atZone(java.time.ZoneId.of("Asia/Shanghai"))
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }

    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
}
