package io.github.xunlian.storage;

import io.github.xunlian.config.CrawlConfig;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * 读写数据库中的默认检测参数，兼容旧配置文件导入及显式文件读写。
 *
 * @author zanghaibin
 */
public class CrawlSettingsStore {
    private final Path file;
    private AppDatabase database;

    public CrawlSettingsStore(Path file) {
        this.file = file.toAbsolutePath();
    }

    public CrawlSettingsStore(Path legacyFile, AppDatabase database) {
        this(legacyFile);
        this.database = database;
    }

    /** 创建默认数据库设置存储器，首次自动读取旧配置文件。 */
    public static CrawlSettingsStore defaultStore() {
        CrawlSettingsStore store =
                new CrawlSettingsStore(
                        Path.of(System.getProperty("user.dir"), "settings.properties"));
        store.database = AppDatabase.defaultDatabase();
        return store;
    }

    /** 读取已保存的默认检测参数；缺少文件时使用初始值。 */
    public CrawlConfig load() throws IOException {
        CrawlConfig c = new CrawlConfig();
        if (database == null && !Files.exists(file)) { c.textDetection.initializeDictionary(); return c; }
        Properties p = database == null ? new Properties() : database.loadProperties("crawl", file);
        try (Reader reader =
                database == null
                        ? Files.newBufferedReader(file, StandardCharsets.UTF_8)
                        : new java.io.StringReader("")) {
            if (database == null) p.load(reader);
            c.threads = Integer.parseInt(p.getProperty("threads", String.valueOf(c.threads)));
            c.maxDepth = Integer.parseInt(p.getProperty("maxDepth", String.valueOf(c.maxDepth)));
            c.maxPages = Integer.parseInt(p.getProperty("maxPages", String.valueOf(c.maxPages)));
            c.timeoutMs = Integer.parseInt(p.getProperty("timeoutMs", String.valueOf(c.timeoutMs)));
            c.delayMs = Integer.parseInt(p.getProperty("delayMs", String.valueOf(c.delayMs)));
            c.browserCount =
                    Integer.parseInt(p.getProperty("browserCount", String.valueOf(c.browserCount)));
            c.maxPaginationClicks =
                    Integer.parseInt(
                            p.getProperty(
                                    "maxPaginationClicks", String.valueOf(c.maxPaginationClicks)));
            c.renderWaitMs = Integer.parseInt(p.getProperty("renderWaitMs", String.valueOf(c.renderWaitMs)));
            c.showBrowser = readBoolean(p, "showBrowser", c.showBrowser);
            c.checkExternal = readBoolean(p, "checkExternal", c.checkExternal);
            c.checkResources = readBoolean(p, "checkResources", c.checkResources);
            c.checkSensitiveContent = readBoolean(p, "checkSensitiveContent", c.checkSensitiveContent);
            if (p.containsKey("textDetection")) c.textDetection = (database == null ? new com.google.gson.Gson()
                    : ConfigJson.GSON).fromJson(
                    p.getProperty("textDetection"), io.github.xunlian.config.TextDetectionConfig.class);
            c.includeSubdomains = readBoolean(p, "includeSubdomains", c.includeSubdomains);
            c.insecure = readBoolean(p, "insecure", c.insecure);
            c.renderMode =
                    CrawlConfig.RenderMode.valueOf(
                            p.getProperty("renderMode", c.renderMode.name()));
            c.excludes = p.getProperty("excludes", c.excludes);
            c.forceRenderPaths = p.getProperty("forceRenderPaths", "");
            c.ignoredQueryParameters = p.getProperty("ignoredQueryParameters", "");
            boolean initialized;
            if (database != null) {
                DetectWordStore words = new DetectWordStore(database);
                words.ensureMigrated();
                // 新版配置不内嵌词库全文，读取独立表内容；旧版内嵌词库继续以原内容为准。
                if (p.containsKey("textDetection")
                        && (c.textDetection.rulesCsv == null || c.textDetection.rulesCsv.isBlank()))
                    c.textDetection.rulesCsv = words.loadCsv(DetectWordStore.DEFAULT_PROFILE);
                initialized = c.textDetection.initializeDictionary();
                if (initialized)
                    words.save(
                            DetectWordStore.DEFAULT_PROFILE,
                            io.github.xunlian.text.WordDictionary.parse(c.textDetection.rulesCsv));
            } else initialized = c.textDetection.initializeDictionary();
            validate(c);
            // Windows 下先释放旧配置文件句柄，再执行原子替换。
            reader.close();
            if (initialized) save(c);
            if (database != null) database.importPropertiesIfMissing("crawl", p);
            return c;
        } catch (IllegalArgumentException | com.google.gson.JsonParseException ex) {
            throw new IOException("保存的检测设置无效：" + ex.getMessage(), ex);
        }
    }

    /** 验证并持久化默认检测参数。 */
    public void save(CrawlConfig c) throws IOException {
        validate(c);
        Properties p = new Properties();
        p.setProperty("threads", String.valueOf(c.threads));
        p.setProperty("maxDepth", String.valueOf(c.maxDepth));
        p.setProperty("maxPages", String.valueOf(c.maxPages));
        p.setProperty("timeoutMs", String.valueOf(c.timeoutMs));
        p.setProperty("delayMs", String.valueOf(c.delayMs));
        p.setProperty("browserCount", String.valueOf(c.browserCount));
        p.setProperty("maxPaginationClicks", String.valueOf(c.maxPaginationClicks));
        p.setProperty("renderWaitMs", String.valueOf(c.renderWaitMs));
        p.setProperty("showBrowser", String.valueOf(c.showBrowser));
        p.setProperty("checkExternal", String.valueOf(c.checkExternal));
        p.setProperty("checkResources", String.valueOf(c.checkResources));
        p.setProperty("checkSensitiveContent", String.valueOf(c.checkSensitiveContent));
        p.setProperty("textDetection", (database == null ? new com.google.gson.Gson() : ConfigJson.GSON)
                .toJson(c.textDetection));
        p.setProperty("includeSubdomains", String.valueOf(c.includeSubdomains));
        p.setProperty("insecure", String.valueOf(c.insecure));
        p.setProperty("renderMode", c.renderMode.name());
        p.setProperty("excludes", c.excludes);
        p.setProperty("forceRenderPaths", c.forceRenderPaths);
        p.setProperty("ignoredQueryParameters", c.ignoredQueryParameters);
        if (database != null) {
            DetectWordStore words = new DetectWordStore(database);
            words.ensureMigrated();
            // 词库全文保存到独立表，配置 JSON 仅保留其余错敏词参数。
            words.save(
                    DetectWordStore.DEFAULT_PROFILE,
                    io.github.xunlian.text.WordDictionary.parse(c.textDetection.rulesCsv));
            database.saveProperties("crawl", p);
            return;
        }
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "settings-", ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                p.store(writer, "Xunlian default crawl settings");
            }
            try {
                Files.move(
                        temporary,
                        file,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** 检查检测参数的取值范围和排除规则。 */
    public static void validate(CrawlConfig c) {
        if (c.textDetection == null) c.textDetection = new io.github.xunlian.config.TextDetectionConfig();
        c.textDetection.validate();
        requireRange("threads", c.threads, 1, 128);
        requireRange("maxDepth", c.maxDepth, 0, 1000);
        requireRange("maxPages", c.maxPages, 0, 10000000);
        requireRange("timeoutMs", c.timeoutMs, 1000, 300000);
        requireRange("delayMs", c.delayMs, 0, 60000);
        requireRange("renderWaitMs", c.renderWaitMs, 500, 300000);
        requireRange("browserCount", c.browserCount, 1, 8);
        requireRange("maxPaginationClicks", c.maxPaginationClicks, 0, 5000);
        if (c.timeoutMs % 1000 != 0) throw new IllegalArgumentException("超时必须为整秒");
        if (c.renderMode == null || c.excludes == null)
            throw new IllegalArgumentException("设置缺少渲染模式或排除规则");
        if (c.forceRenderPaths == null || c.ignoredQueryParameters == null)
            throw new IllegalArgumentException("路径或查询参数规则不能为空值");
        for (String rule : c.forceRenderPaths.split("\\r?\\n"))
            if (!rule.isBlank() && !rule.trim().startsWith("#")) Pattern.compile(rule.trim());
        for (String name : c.ignoredQueryParameters.split("\\r?\\n"))
            if (!name.isBlank() && !name.trim().startsWith("#") && !name.trim().matches("[A-Za-z0-9_.~-]+"))
                throw new IllegalArgumentException("去重参数只能填写参数名，每行一个");
        for (String line : c.excludes.split("\r?\n")) {
            String rule = line.trim();
            if (rule.startsWith("regex:")) Pattern.compile(rule.substring(6).trim());
        }
    }

    private static void requireRange(String name, int value, int min, int max) {
        if (value < min || value > max)
            throw new IllegalArgumentException(name + " 超出范围 " + min + "～" + max);
    }

    private static boolean readBoolean(Properties p, String key, boolean fallback) {
        String value = p.getProperty(key, String.valueOf(fallback));
        if (!value.equalsIgnoreCase("true") && !value.equalsIgnoreCase("false")) {
            throw new IllegalArgumentException(key + " 必须是 true 或 false");
        }
        return Boolean.parseBoolean(value);
    }
}
