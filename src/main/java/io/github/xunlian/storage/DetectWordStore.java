package io.github.xunlian.storage;

import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.config.TextDetectionConfig;
import io.github.xunlian.text.WordDictionary;
import io.github.xunlian.util.UrlUtil;

import java.io.IOException;
import java.io.StringReader;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * 以独立表 wcm_detect_word 保存错敏词词库规则，默认词库与站点词库按配置范围隔离。
 *
 * <p>profile 为空串表示默认词库，站点词库以主机名区分。站点保存与默认词库相同的规则时
 * 不单独落表，避免每个站点复制一份默认词库；站点显式清空词库时写入哨兵行，读取时不回退
 * 默认词库。首次使用时自动把旧版配置 JSON 内嵌的词库迁移到独立表，旧数据保持原样。
 *
 * @author zanghaibin
 */
public final class DetectWordStore {
    public static final String DEFAULT_PROFILE = "";
    private static final String MIGRATED_KEY = "detect-words-migrated";
    private static final String EMPTY_SENTINEL_ID = "__EMPTY__";

    /** 词库分页查询允许的排序列，与词库表格列一一对应，防止排序字段被拼接注入。 */
    private static final java.util.Set<String> SORTABLE_COLUMNS = java.util.Set.of(
            "word", "detect_type", "error_type", "suggestion", "suggestion_desc", "error_level", "ordinal");

    /** 本次进程的草稿范围前缀；草稿仅存在于编辑会话中，重启后按会话号清理遗留。 */
    private static final String DRAFT_PREFIX = "$draft:";
    private static final String SESSION_ID = java.util.UUID.randomUUID().toString().replace("-", "");

    private final AppDatabase database;
    private boolean staleDraftsSwept;

    public DetectWordStore(AppDatabase database) {
        this.database = database;
    }

    /** 读取指定范围的词库规则，按保存时的顺序返回；未配置或已清空时返回空列表。 */
    public List<WordDictionary.Rule> load(String profile) throws IOException {
        try (Connection c = database.open();
                PreparedStatement p =
                        c.prepareStatement(
                                "SELECT id,word,detect_type,error_type,suggestion,suggestion_desc,error_level,"
                                        + " site_host FROM wcm_detect_word WHERE profile=? ORDER BY ordinal")) {
            p.setString(1, normalized(profile));
            List<WordDictionary.Rule> rules = new ArrayList<>();
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) {
                    String id = r.getString(1);
                    if (EMPTY_SENTINEL_ID.equals(id)) continue;
                    rules.add(
                            new WordDictionary.Rule(
                                    id, r.getString(2), r.getString(3), r.getString(4), r.getString(5),
                                    r.getString(6), r.getString(7), r.getString(8)));
                }
            }
            return rules;
        } catch (SQLException error) {
            io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", error);
            throw new IOException("读取词库失败", error);
        }
    }

    /** 读取指定范围词库并导出为 CSV 文本。 */
    public String loadCsv(String profile) throws IOException {
        return WordDictionary.export(load(profile));
    }

    /** 全量替换指定范围词库，复用词库 CSV 校验；站点清空词库时保留哨兵行。 */
    public void save(String profile, List<WordDictionary.Rule> rules) throws IOException {
        List<WordDictionary.Rule> validated = WordDictionary.parse(WordDictionary.export(rules));
        String scope = normalized(profile);
        try (Connection c = database.open()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement delete =
                        c.prepareStatement("DELETE FROM wcm_detect_word WHERE profile=?")) {
                    delete.setString(1, scope);
                    delete.executeUpdate();
                }
                try (PreparedStatement insert =
                        c.prepareStatement(
                                "INSERT INTO wcm_detect_word(profile,id,word,detect_type,error_type,suggestion,"
                                        + "suggestion_desc,error_level,site_host,ordinal) VALUES(?,?,?,?,?,?,?,?,?,?)")) {
                    int ordinal = 0;
                    for (WordDictionary.Rule rule : validated) {
                        insert.setString(1, scope);
                        insert.setString(2, rule.id());
                        insert.setString(3, rule.word());
                        insert.setString(4, rule.detectType());
                        insert.setString(5, rule.category());
                        insert.setString(6, rule.replacement());
                        insert.setString(7, rule.description());
                        insert.setString(8, rule.severity());
                        insert.setString(9, rule.host());
                        insert.setInt(10, ordinal++);
                        insert.addBatch();
                    }
                    // 站点范围显式清空词库时保留哨兵行，读取时不回退默认词库。
                    if (validated.isEmpty() && !scope.equals(DEFAULT_PROFILE)) {
                        insert.setString(1, scope);
                        insert.setString(2, EMPTY_SENTINEL_ID);
                        insert.setString(3, "");
                        insert.setString(4, "empty");
                        insert.setString(5, "");
                        insert.setString(6, "");
                        insert.setString(7, "");
                        insert.setString(8, "");
                        insert.setString(9, "");
                        insert.setInt(10, 0);
                        insert.addBatch();
                    }
                    insert.executeBatch();
                }
                c.commit();
            } catch (Exception ex) {
                c.rollback();
                io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", ex);
                throw new IOException("保存词库失败", ex);
            }
        } catch (SQLException error) {
            io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", error);
            throw new IOException("保存词库失败", error);
        }
    }

    /** 解析 CSV 文本并全量替换指定范围词库。 */
    public void saveCsv(String profile, String csv) throws IOException {
        save(profile, WordDictionary.parse(csv));
    }

    /** 判断指定范围是否已保存词库（含站点显式清空时的哨兵行）。 */
    public boolean exists(String profile) throws IOException {
        try (Connection c = database.open();
                PreparedStatement p =
                        c.prepareStatement("SELECT COUNT(*) FROM wcm_detect_word WHERE profile=?")) {
            p.setString(1, normalized(profile));
            try (ResultSet r = p.executeQuery()) {
                return r.next() && r.getInt(1) > 0;
            }
        } catch (SQLException error) {
            io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", error);
            throw new IOException("读取词库失败", error);
        }
    }

    /** 按关键字与红黑类型统计规则条数，用于计算物理分页的总页数。 */
    public long count(String profile, String search, String detectType) throws IOException {
        StringBuilder sql = new StringBuilder(
                "SELECT COUNT(*) FROM wcm_detect_word WHERE profile=? AND id<>'" + EMPTY_SENTINEL_ID + "'");
        List<Object> params = new ArrayList<>();
        appendFilters(sql, params, search, detectType);
        try (Connection c = database.open();
                PreparedStatement p = c.prepareStatement(sql.toString())) {
            p.setString(1, normalized(profile));
            for (int i = 0; i < params.size(); i++) p.setObject(i + 2, params.get(i));
            try (ResultSet r = p.executeQuery()) {
                return r.next() ? r.getLong(1) : 0;
            }
        } catch (SQLException error) {
            io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", error);
            throw new IOException("读取词库失败", error);
        }
    }

    /** 物理分页读取规则：过滤、排序与 LIMIT/OFFSET 均在数据库完成，仅返回当前页。 */
    public List<WordDictionary.Rule> page(String profile, String search, String detectType,
            String sortColumn, boolean ascending, int offset, int limit) throws IOException {
        if (limit <= 0 || offset < 0) throw new IllegalArgumentException("分页参数无效");
        String order = SORTABLE_COLUMNS.contains(sortColumn) ? sortColumn : "ordinal";
        StringBuilder sql = new StringBuilder(
                "SELECT id,word,detect_type,error_type,suggestion,suggestion_desc,error_level,site_host"
                        + " FROM wcm_detect_word WHERE profile=? AND id<>'" + EMPTY_SENTINEL_ID + "'");
        List<Object> params = new ArrayList<>();
        appendFilters(sql, params, search, detectType);
        sql.append(" ORDER BY ").append(order).append(ascending ? " ASC" : " DESC")
                .append(",ordinal ASC,word ASC LIMIT ? OFFSET ?");
        try (Connection c = database.open();
                PreparedStatement p = c.prepareStatement(sql.toString())) {
            p.setString(1, normalized(profile));
            for (int i = 0; i < params.size(); i++) p.setObject(i + 2, params.get(i));
            p.setInt(params.size() + 2, limit);
            p.setInt(params.size() + 3, offset);
            List<WordDictionary.Rule> rules = new ArrayList<>();
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) {
                    rules.add(new WordDictionary.Rule(r.getString(1), r.getString(2), r.getString(3),
                            r.getString(4), r.getString(5), r.getString(6), r.getString(7), r.getString(8)));
                }
            }
            return rules;
        } catch (SQLException error) {
            io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", error);
            throw new IOException("读取词库失败", error);
        }
    }

    /** 追加一条规则到指定范围末尾；ID 与已有规则重复时由数据库主键拒绝。 */
    public void insert(String profile, WordDictionary.Rule rule) throws IOException {
        String scope = normalized(profile);
        try (Connection c = database.open()) {
            int ordinal = 0;
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT COALESCE(MAX(ordinal),-1)+1 FROM wcm_detect_word WHERE profile=?")) {
                p.setString(1, scope);
                try (ResultSet r = p.executeQuery()) {
                    if (r.next()) ordinal = r.getInt(1);
                }
            }
            try (PreparedStatement p = c.prepareStatement(
                    "INSERT INTO wcm_detect_word(profile,id,word,detect_type,error_type,suggestion,"
                            + "suggestion_desc,error_level,site_host,ordinal) VALUES(?,?,?,?,?,?,?,?,?,?)")) {
                p.setString(1, scope);
                p.setString(2, rule.id());
                p.setString(3, rule.word());
                p.setString(4, rule.detectType());
                p.setString(5, rule.category());
                p.setString(6, rule.replacement());
                p.setString(7, rule.description());
                p.setString(8, rule.severity());
                p.setString(9, rule.host());
                p.setInt(10, ordinal);
                p.executeUpdate();
            }
        } catch (SQLException error) {
            io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", error);
            throw new IOException("写入词库失败", error);
        }
    }

    /** 按 ID 更新指定范围的一条规则，改动立即生效。 */
    public void update(String profile, WordDictionary.Rule rule) throws IOException {
        try (Connection c = database.open();
                PreparedStatement p = c.prepareStatement(
                        "UPDATE wcm_detect_word SET word=?,detect_type=?,error_type=?,suggestion=?,"
                                + "suggestion_desc=?,error_level=?,site_host=? WHERE profile=? AND id=?")) {
            p.setString(1, rule.word());
            p.setString(2, rule.detectType());
            p.setString(3, rule.category());
            p.setString(4, rule.replacement());
            p.setString(5, rule.description());
            p.setString(6, rule.severity());
            p.setString(7, rule.host());
            p.setString(8, normalized(profile));
            p.setString(9, rule.id());
            p.executeUpdate();
        } catch (SQLException error) {
            io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", error);
            throw new IOException("写入词库失败", error);
        }
    }

    /** 按 ID 批量删除指定范围的规则。 */
    public void delete(String profile, List<String> ids) throws IOException {
        if (ids == null || ids.isEmpty()) return;
        StringBuilder sql = new StringBuilder("DELETE FROM wcm_detect_word WHERE profile=? AND id IN (");
        for (int i = 0; i < ids.size(); i++) sql.append(i == 0 ? "?" : ",?");
        sql.append(')');
        try (Connection c = database.open();
                PreparedStatement p = c.prepareStatement(sql.toString())) {
            p.setString(1, normalized(profile));
            for (int i = 0; i < ids.size(); i++) p.setString(i + 2, ids.get(i));
            p.executeUpdate();
        } catch (SQLException error) {
            io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", error);
            throw new IOException("删除词库失败", error);
        }
    }

    /** 复制指定范围为编辑草稿并返回草稿范围名；草稿内的修改不影响原范围。 */
    public String copyAsDraft(String profile) throws IOException {
        sweepStaleDrafts();
        String draft = DRAFT_PREFIX + SESSION_ID + ":"
                + java.util.UUID.randomUUID().toString().replace("-", "");
        try (Connection c = database.open();
                PreparedStatement p = c.prepareStatement(
                        "INSERT INTO wcm_detect_word(profile,id,word,detect_type,error_type,suggestion,"
                                + "suggestion_desc,error_level,site_host,ordinal) "
                                + "SELECT ?,id,word,detect_type,error_type,suggestion,suggestion_desc,"
                                + "error_level,site_host,ordinal FROM wcm_detect_word WHERE profile=?"
                                + " AND id<>'" + EMPTY_SENTINEL_ID + "'")) {
            p.setString(1, draft);
            p.setString(2, normalized(profile));
            p.executeUpdate();
            return draft;
        } catch (SQLException error) {
            io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", error);
            throw new IOException("创建词库草稿失败", error);
        }
    }

    /** 删除草稿等临时范围。 */
    public void dropProfile(String profile) throws IOException {
        try (Connection c = database.open();
                PreparedStatement p =
                        c.prepareStatement("DELETE FROM wcm_detect_word WHERE profile=?")) {
            p.setString(1, normalized(profile));
            p.executeUpdate();
        } catch (SQLException error) {
            io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", error);
            throw new IOException("删除词库失败", error);
        }
    }

    /** 首次创建草稿前清理历史会话遗留的草稿范围，保留本次会话的草稿。 */
    private void sweepStaleDrafts() throws IOException {
        if (staleDraftsSwept) return;
        staleDraftsSwept = true;
        try (Connection c = database.open();
                PreparedStatement p = c.prepareStatement(
                        "DELETE FROM wcm_detect_word WHERE profile LIKE ? AND profile NOT LIKE ?")) {
            p.setString(1, DRAFT_PREFIX + "%");
            p.setString(2, DRAFT_PREFIX + SESSION_ID + "%");
            p.executeUpdate();
        } catch (SQLException error) {
            io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", error);
            throw new IOException("清理词库草稿失败", error);
        }
    }

    /** 追加关键字与红黑类型筛选；关键字同时匹配原始代码与界面显示名称。 */
    private static void appendFilters(StringBuilder sql, List<Object> params, String search, String detectType) {
        if (detectType != null && !detectType.isEmpty()) {
            sql.append(" AND detect_type=?");
            params.add(detectType);
        }
        if (search == null || search.isBlank()) return;
        sql.append(" AND (LOWER(word) LIKE ? ESCAPE '\\' OR LOWER(detect_type) LIKE ? ESCAPE '\\'")
                .append(" OR LOWER(error_type) LIKE ? ESCAPE '\\' OR LOWER(suggestion) LIKE ? ESCAPE '\\'")
                .append(" OR LOWER(suggestion_desc) LIKE ? ESCAPE '\\' OR LOWER(error_level) LIKE ? ESCAPE '\\'")
                .append(" OR ").append(displayLabel("detect_type")).append(" LIKE ? ESCAPE '\\'")
                .append(" OR ").append(displayLabel("error_type")).append(" LIKE ? ESCAPE '\\'")
                .append(" OR ").append(displayLabel("error_level")).append(" LIKE ? ESCAPE '\\')");
        String like = likePattern(search);
        for (int i = 0; i < 9; i++) params.add(like);
    }

    /** 生成按界面显示名称匹配的表达式，与 WordDictionary.displayCode 的映射一致。 */
    private static String displayLabel(String column) {
        return "LOWER(CASE " + column + " WHEN 'black' THEN '问题词' WHEN 'red' THEN '白名单'"
                + " WHEN 'white' THEN '白名单' WHEN 'error' THEN '错别字' WHEN 'sensitive' THEN '敏感词'"
                + " WHEN 'general' THEN '一般' WHEN 'grave' THEN '严重' ELSE " + column + " END)";
    }

    /** 转义 LIKE 通配符，保持与原内存筛选一致的“包含”语义。 */
    private static String likePattern(String search) {
        StringBuilder pattern = new StringBuilder("%");
        for (char c : search.trim().toLowerCase(java.util.Locale.ROOT).toCharArray()) {
            if (c == '\\' || c == '%' || c == '_') pattern.append('\\');
            pattern.append(c);
        }
        return pattern.append('%').toString();
    }

    /** 删除站点范围词库，使该站点读取时回退默认词库。 */
    public void clear(String profile) throws IOException {
        try (Connection c = database.open();
                PreparedStatement p = c.prepareStatement("DELETE FROM wcm_detect_word WHERE profile=?")) {
            p.setString(1, normalized(profile));
            p.executeUpdate();
        } catch (SQLException error) {
            io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", error);
            throw new IOException("清除词库失败", error);
        }
    }

    /** 判断词库 CSV 与当前默认词库等价（忽略表头及导出格式差异）。 */
    public boolean sameAsDefault(String csv) throws IOException {
        return canonical(csv).equals(canonical(loadCsv(DEFAULT_PROFILE)));
    }

    /**
     * 新版持久化配置未内嵌词库时，按主机名回填站点或默认词库；旧版内嵌词库保持原样。
     *
     * @param config 待回填的错敏词配置，可为 null
     * @param url 站点地址或主机名，用于确定词库范围
     */
    public void resolve(TextDetectionConfig config, String url) throws IOException {
        if (config == null) return;
        // 旧版配置 JSON 仍内嵌词库全文，继续使用扫描当时的规则。
        if (config.rulesCsv != null && !config.rulesCsv.isBlank()) return;
        ensureMigrated();
        String profile = UrlUtil.hostOf(url == null ? "" : url);
        List<WordDictionary.Rule> rules = null;
        if (!profile.isEmpty()) {
            try (Connection c = database.open();
                    PreparedStatement p =
                            c.prepareStatement("SELECT COUNT(*) FROM wcm_detect_word WHERE profile=?")) {
                p.setString(1, profile);
                try (ResultSet r = p.executeQuery()) {
                    if (r.next() && r.getInt(1) > 0) rules = load(profile);
                }
            } catch (SQLException error) {
                io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", error);
                throw new IOException("读取词库失败", error);
            }
        }
        if (rules == null) rules = load(DEFAULT_PROFILE);
        config.rulesCsv = WordDictionary.export(rules);
    }

    /** 首次使用时把旧版配置 JSON 内嵌词库迁移到独立表；与默认词库相同的站点词库不重复保存。 */
    public void ensureMigrated() throws IOException {
        if (database.read(MIGRATED_KEY) == null) {
            String defaultCsv = migrateDefaultProfile();
            migrateSiteProfiles(defaultCsv);
            database.write(MIGRATED_KEY, "1");
        }
    }

    /** 按内容指纹保存不可变词库快照，与扫描结果使用同一事务提交。 */
    static void captureRevision(Connection c, TextDetectionConfig config) throws SQLException {
        if (config == null || config.rulesCsv == null) return;
        String csv = WordDictionary.export(WordDictionary.parse(config.rulesCsv));
        String revision = io.github.xunlian.text.TextDetectionEngine.hash(csv);
        AppDatabase.insertConfigIfMissing(c, "dictionary-revision:" + revision, csv);
        config.dictionaryRevision = revision;
    }

    /** 历史只恢复扫描当时的快照；旧历史不以当前词库冒充原始策略。 */
    public void resolveHistorical(TextDetectionConfig config) throws IOException {
        if (config == null || config.rulesCsv != null && !config.rulesCsv.isBlank()) return;
        String revision = config.dictionaryRevision;
        if (revision == null || revision.isBlank() || revision.equals("legacy-unavailable")) {
            config.dictionaryRevision = "legacy-unavailable";
            return;
        }
        String csv = database.read("dictionary-revision:" + revision);
        if (csv == null) throw new IOException("历史词库快照缺失：" + revision);
        if (!io.github.xunlian.text.TextDetectionEngine.hash(csv).equals(revision))
            throw new IOException("历史词库快照校验失败");
        config.rulesCsv = csv;
    }

    /** 旧断点没有可还原规则时拒绝混用当前规则，保留断点供用户检查。 */
    public void resolveCheckpoint(TextDetectionConfig config) throws IOException {
        resolveHistorical(config);
        if (config != null && "legacy-unavailable".equals(config.dictionaryRevision))
            throw new IOException("旧断点未保存词库快照，无法按原策略继续；请保留历史并重新检测");
    }

    /** 迁移默认设置内嵌的词库，返回旧词库 CSV（未内嵌时为 null）。 */
    private String migrateDefaultProfile() throws IOException {
        String content = database.read("crawl");
        if (content == null) return null;
        Properties properties = new Properties();
        try {
            properties.load(new StringReader(content));
        } catch (java.io.IOException ex) {
            throw new IOException("迁移默认词库失败：默认设置内容无法解析", ex);
        }
        String textDetection = properties.getProperty("textDetection");
        if (textDetection == null) return null;
        try {
            TextDetectionConfig legacy = new com.google.gson.Gson().fromJson(textDetection, TextDetectionConfig.class);
            if (legacy == null || legacy.rulesCsv == null || legacy.rulesCsv.isBlank()) return null;
            save(DEFAULT_PROFILE, WordDictionary.parse(legacy.rulesCsv));
            return legacy.rulesCsv;
        } catch (RuntimeException ex) {
            io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", ex);
            throw new IOException("迁移默认词库失败：" + ex.getMessage(), ex);
        }
    }

    /** 迁移站点独立配置内嵌的词库；与默认词库相同或损坏的条目跳过。 */
    private void migrateSiteProfiles(String defaultCsv) throws IOException {
        List<String[]> pending = new ArrayList<>();
        try (Connection c = database.open();
                PreparedStatement p =
                        c.prepareStatement(
                                "SELECT content FROM app_config WHERE config_key LIKE 'site-crawl:%'")) {
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) {
                    try {
                        CrawlConfig legacy =
                                new com.google.gson.Gson().fromJson(r.getString(1), CrawlConfig.class);
                        if (legacy == null || legacy.textDetection == null) continue;
                        String csv = legacy.textDetection.rulesCsv;
                        if (csv == null || csv.isBlank()) continue;
                        if (defaultCsv != null && canonical(csv).equals(canonical(defaultCsv))) continue;
                        String host = UrlUtil.hostOf(legacy.startUrl == null ? "" : legacy.startUrl);
                        if (host.isEmpty()) continue;
                        pending.add(new String[] {host, csv});
                    } catch (RuntimeException skipped) {
                        io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", skipped);
                        // 单个损坏的站点配置不阻塞其他词库迁移。
                    }
                }
            }
        } catch (SQLException error) {
            io.github.xunlian.util.AppLog.error("DetectWordStore 操作异常", error);
            throw new IOException("迁移站点词库失败", error);
        }
        for (String[] entry : pending) save(entry[0], WordDictionary.parse(entry[1]));
    }

    /** 忽略表头和导出格式差异，得到可比较的词库标准形式。 */
    static String canonical(String csv) {
        return WordDictionary.export(WordDictionary.parse(csv));
    }

    private static String normalized(String profile) {
        return profile == null ? "" : profile.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
