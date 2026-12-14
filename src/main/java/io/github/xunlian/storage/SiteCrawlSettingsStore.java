package io.github.xunlian.storage;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.util.UrlUtil;
import java.io.IOException;

/**
 * 按规范化网站入口保存独立检测参数，未配置时使用本次任务设置。
 *
 * @author zanghaibin
 */
public final class SiteCrawlSettingsStore {
    private final AppDatabase database;
    public SiteCrawlSettingsStore(AppDatabase database) { this.database = database; }
    public static SiteCrawlSettingsStore defaultStore() {
        return new SiteCrawlSettingsStore(AppDatabase.defaultDatabase());
    }
    private String key(String url) {
        String normalized = UrlUtil.normalizeInput(url);
        if (normalized == null) throw new IllegalArgumentException("网站地址无效");
        String entry = normalized.replaceFirst("(?i)^https?://", "");
        try {
            return "site-crawl:" + java.util.HexFormat.of().formatHex(java.security.MessageDigest
                    .getInstance("SHA-256").digest(entry.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    public CrawlConfig load(String url) throws IOException {
        String json = database.read(key(url));
        if (json == null || json.equals("null")) return null;
        try {
            CrawlConfig config = ConfigJson.GSON.fromJson(json, CrawlConfig.class);
            // 新版配置不内嵌词库全文，读取时按主机名回填站点或默认词库。
            new DetectWordStore(database).resolve(config.textDetection, config.startUrl);
            CrawlSettingsStore.validate(config);
            return config;
        } catch (RuntimeException ex) { throw new IOException("站点检测设置无效：" + url, ex); }
    }
    public void save(String url, CrawlConfig config) throws IOException {
        CrawlSettingsStore.validate(config);
        DetectWordStore words = new DetectWordStore(database);
        words.ensureMigrated();
        // 与默认词库相同的站点词库不单独保存，避免每个站点复制一份默认词库。
        if (words.sameAsDefault(config.textDetection.rulesCsv)) words.clear(UrlUtil.hostOf(url));
        else words.save(UrlUtil.hostOf(url),
                io.github.xunlian.text.WordDictionary.parse(config.textDetection.rulesCsv));
        database.write(key(url), ConfigJson.GSON.toJson(config.copyForSite(url)));
    }
    public void clear(String url) throws IOException {
        new DetectWordStore(database).clear(UrlUtil.hostOf(url));
        database.write(key(url), "null");
    }
    public CrawlConfig resolve(String url, CrawlConfig fallback) throws IOException {
        CrawlConfig config = load(url);
        CrawlConfig resolved = (config == null ? fallback : config).copyForSite(url);
        resolved.settingsSource = config == null ? "任务设置" : "站点独立设置";
        return resolved;
    }
}
