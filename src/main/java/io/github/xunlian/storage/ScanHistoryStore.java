package io.github.xunlian.storage;

import com.google.gson.*;

import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.model.LinkRecord;

import java.io.IOException;
import java.sql.*;
import java.util.*;

/**
 * 按执行保存检测概况、配置快照和全部链接证据，事务更新结果并分页读取历史。
 *
 * @author zanghaibin
 */
public final class ScanHistoryStore {
    private static final Gson JSON = ConfigJson.GSON;
    private final AppDatabase database;

    public ScanHistoryStore(AppDatabase database) {
        this.database = database;
    }

    public static ScanHistoryStore defaultStore() {
        return new ScanHistoryStore(AppDatabase.defaultDatabase());
    }

    /**
     * 表示历史列表的一次执行及汇总计数。
     *
     * @author zanghaibin
     */
    public record Entry(
            String id,
            String name,
            String kind,
            long started,
            String state,
            int checked,
            int broken,
            int warn,
            int sensitiveCount,
            int textCount) {
        public Entry(String id, String name, String kind, long started, String state, int checked, int broken, int warn) {
            this(id, name, kind, started, state, checked, broken, warn, 0, 0);
        }
    }

    /**
     * 保存一次历史执行的完整只读数据集合。
     *
     * @author zanghaibin
     */
    public record Snapshot(List<Crawler.Summary> summaries, List<LinkRecord> records) {}

    public String start(String name, String kind) throws IOException {
        return start(name, kind, null);
    }

    public String start(String name, String kind, String taskId) throws IOException {
        String id = UUID.randomUUID().toString();
        try (Connection c = database.open();
                PreparedStatement p =
                        c.prepareStatement(
                                "INSERT INTO scan_run(id,name,kind,started,state,task_id)"
                                        + " VALUES(?,?,?,?,?,?)")) {
            p.setString(1, id);
            p.setString(2, name);
            p.setString(3, kind);
            p.setLong(4, System.currentTimeMillis());
            p.setString(5, "检测中");
            p.setString(6, taskId);
            p.executeUpdate();
            return id;
        } catch (SQLException ex) {
                io.github.xunlian.util.AppLog.error("ScanHistoryStore 操作异常", ex);
            throw new IOException("创建检测历史失败", ex);
        }
    }

    public void save(
            String id, List<Crawler.Summary> summaries, List<LinkRecord> records, boolean stopped)
            throws IOException {
        boolean partial =
                stopped
                        || summaries.stream()
                                .anyMatch(
                                        s ->
                                                s.stopped
                                                        || !s.finished
                                                        || s.pending > 0
                                                        || !s.renderFailures.isEmpty());
        try (Connection c = database.open()) {
            c.setAutoCommit(false);
            try {
                for (var summary : summaries)
                    if (summary != null && summary.config != null)
                        DetectWordStore.captureRevision(c, summary.config.textDetection);
                try (PreparedStatement p =
                        c.prepareStatement(
                                "UPDATE scan_run SET"
                                    + " finished=?,state=?,checked=?,broken=?,warn=?,summaries=?"
                                    + " WHERE id=?")) {
                    p.setLong(1, System.currentTimeMillis());
                    p.setString(2, stopped ? "已停止" : partial ? "部分完成" : "已完成");
                    p.setInt(3, summaries.stream().mapToInt(s -> s.checked).sum());
                    p.setInt(4, summaries.stream().mapToInt(s -> s.broken).sum());
                    p.setInt(5, summaries.stream().mapToInt(s -> s.warn).sum());
                    p.setString(6, JSON.toJson(summaries));
                    p.setString(7, id);
                    if (p.executeUpdate() != 1) throw new SQLException("历史执行不存在");
                }
                try (PreparedStatement p =
                        c.prepareStatement("DELETE FROM scan_link WHERE run_id=?")) {
                    p.setString(1, id);
                    p.executeUpdate();
                }
                try (PreparedStatement p =
                        c.prepareStatement(
                                "INSERT INTO scan_link(run_id,ordinal,content) VALUES(?,?,?)")) {
                    int index = 0;
                    for (LinkRecord record : records) {
                        p.setString(1, id);
                        p.setInt(2, index++);
                        p.setString(3, JSON.toJson(Objects.requireNonNull(record, "检测记录不能为空")));
                        p.addBatch();
                        if (index % 500 == 0) p.executeBatch();
                    }
                    p.executeBatch();
                }
                try (PreparedStatement p = c.prepareStatement("DELETE FROM scan_checkpoint WHERE run_id=?")) {
                    p.setString(1, id); p.executeUpdate();
                }
                saveFindingCounts(c, id, records);
                c.commit();
            } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("ScanHistoryStore 操作异常", ex);
                c.rollback();
                throw new IOException("保存检测历史失败，原结果仍保留", ex);
            }
        } catch (SQLException ex) {
                io.github.xunlian.util.AppLog.error("ScanHistoryStore 操作异常", ex);
            throw new IOException("保存检测历史失败", ex);
        }
    }

    /** 删除单条扫描历史及其链接明细、本次人工处理记录和可恢复断点；任何失败均回滚。 */
    public void delete(String id) throws IOException {
        if (id == null || id.isBlank()) throw new IOException("历史记录编号不能为空");
        try (Connection c = database.open()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement lock = c.prepareStatement("SELECT state FROM scan_run WHERE id=? FOR UPDATE")) {
                    lock.setString(1, id);
                    try (ResultSet rows = lock.executeQuery()) {
                        if (!rows.next()) throw new SQLException("历史记录不存在或已删除");
                        String state = rows.getString(1);
                        if ("检测中".equals(state) || "已暂停".equals(state))
                            throw new SQLException("该记录正在检测或已暂停，请停止或完成检测后再删除");
                    }
                }
                for (String sql : new String[] {
                        "DELETE FROM manual_review_event WHERE run_id=?",
                        "DELETE FROM manual_review WHERE run_id=?",
                        "DELETE FROM scan_link WHERE run_id=?",
                        "DELETE FROM scan_checkpoint WHERE run_id=?"}) {
                    try (PreparedStatement p = c.prepareStatement(sql)) {
                        p.setString(1, id);
                        p.executeUpdate();
                    }
                }
                try (PreparedStatement p = c.prepareStatement("DELETE FROM scan_run WHERE id=?")) {
                    p.setString(1, id);
                    if (p.executeUpdate() != 1) throw new SQLException("历史记录不存在或已删除");
                }
                c.commit();
            } catch (SQLException ex) {
                c.rollback();
                throw new IOException("删除失败，原历史数据已保留：" + ex.getMessage(), ex);
            }
        } catch (SQLException ex) {
            throw new IOException("删除历史记录失败", ex);
        }
    }

    /** 清除扫描历史和明细，保留配置；任何失败均回滚整次删除。 */
    public int clearHistory() throws IOException {
        try (Connection c = database.open()) {
            c.setAutoCommit(false);
            try (Statement statement = c.createStatement()) {
                try (ResultSet rows = statement.executeQuery(
                        "SELECT COUNT(*) FROM scan_run WHERE state IN ('检测中','已暂停')")) {
                    rows.next();
                    if (rows.getInt(1) > 0) throw new SQLException("存在尚未结束的检测，请完成检测后再清除");
                }
                statement.executeUpdate("DELETE FROM manual_review_event WHERE run_id <> ''");
                statement.executeUpdate("DELETE FROM manual_review WHERE run_id <> ''");
                statement.executeUpdate("DELETE FROM app_config WHERE config_key LIKE 'text-reevaluation:%'");
                statement.executeUpdate("DELETE FROM scan_link");
                int deleted = statement.executeUpdate("DELETE FROM scan_run");
                c.commit();
                return deleted;
            } catch (SQLException ex) {
                c.rollback();
                throw new IOException("清除失败，原历史数据已保留：" + ex.getMessage(), ex);
            }
        } catch (SQLException ex) {
            throw new IOException("清除历史数据失败", ex);
        }
    }

    /** 启动时将上一进程未完成的执行标为中断；不把它们显示为成功。 */
    public void recoverInterrupted() throws IOException {
        try (Connection c = database.open();
                Statement p = c.createStatement()) {
            p.executeUpdate("UPDATE scan_run SET state=CASE WHEN EXISTS(SELECT 1 FROM scan_checkpoint cp WHERE cp.run_id=scan_run.id)"
                    + " THEN '异常中断（可恢复）' ELSE '异常中断（无完整结果）' END WHERE state IN ('检测中','已暂停')");
        } catch (SQLException ex) {
                io.github.xunlian.util.AppLog.error("ScanHistoryStore 操作异常", ex);
            throw new IOException("恢复历史状态失败", ex);
        }
    }

    /** 按编号读取当前元数据，避免跨页选择后沿用过时的暂停状态和统计。 */
    public Entry entry(String id) throws IOException {
        try (Connection c = database.open(); PreparedStatement query = c.prepareStatement(
                "SELECT id,name,kind,started,state,checked,broken,warn,sensitive_count,text_count FROM scan_run WHERE id=?")) {
            query.setString(1, id);
            try (ResultSet r = query.executeQuery()) {
                if (!r.next()) throw new IOException("历史记录不存在或已清除");
                return readEntry(c, r);
            }
        } catch (SQLException ex) { throw new IOException("读取历史元数据失败", ex); }
    }

    public List<Entry> list(int offset, int limit) throws IOException {
        try (Connection c = database.open();
                PreparedStatement p =
                        c.prepareStatement(
                                "SELECT id,name,kind,started,state,checked,broken,warn,sensitive_count,text_count FROM"
                                        + " scan_run ORDER BY started DESC,id LIMIT ? OFFSET ?")) {
            p.setInt(1, limit);
            p.setInt(2, offset);
            List<Entry> entries = new ArrayList<>();
            try (ResultSet r = p.executeQuery()) {
                while (r.next())
                    entries.add(
                            readEntry(c, r));
            }
            return entries;
        } catch (SQLException ex) {
                io.github.xunlian.util.AppLog.error("ScanHistoryStore 操作异常", ex);
            throw new IOException("读取历史列表失败", ex);
        }
    }

    /** 保存命中条数，与结果页统计口径一致，避免历史翻页反复反序列化明细。 */
    static void saveFindingCounts(Connection c, String id, List<LinkRecord> records) throws SQLException {
        saveFindingCounts(c, id, records, false);
    }

    private static void saveFindingCounts(Connection c, String id, List<LinkRecord> records, boolean onlyMissing) throws SQLException {
        int sensitive = 0, text = 0;
        for (LinkRecord record : records) {
            if (record.contentScan != null) sensitive += record.contentScan.findings().size();
            if (record.textScan != null) text += record.textScan.findings().size();
        }
        try (PreparedStatement p = c.prepareStatement(
                "UPDATE scan_run SET sensitive_count=?,text_count=? WHERE id=?"
                        + (onlyMissing ? " AND (sensitive_count IS NULL OR text_count IS NULL)" : ""))) {
            p.setInt(1, sensitive); p.setInt(2, text); p.setString(3, id); p.executeUpdate();
        }
    }

    /** 旧历史仅在汇总缺失时从已保存证据补算，不重新访问网站或执行检测。 */
    private Entry readEntry(Connection c, ResultSet r) throws SQLException, IOException {
        String id = r.getString(1);
        int sensitive = r.getInt(9), text = r.getInt(10);
        if (r.getObject(9) == null || r.getObject(10) == null) {
            saveFindingCounts(c, id, load(id).records(), true);
            try (PreparedStatement p = c.prepareStatement("SELECT sensitive_count,text_count FROM scan_run WHERE id=?")) {
                p.setString(1, id);
                try (ResultSet counts = p.executeQuery()) {
                    if (counts.next()) { sensitive = counts.getInt(1); text = counts.getInt(2); }
                }
            }
        }
        return new Entry(id, r.getString(2), r.getString(3), r.getLong(4), r.getString(5),
                r.getInt(6), r.getInt(7), r.getInt(8), sensitive, text);
    }

    /**
     * 保存对比所需的任务标识和入口集合，不读取链接明细。
     *
     * @author zanghaibin
     */
    public record ComparisonScope(String taskId, Set<String> urls) {}

    public Map<String, ComparisonScope> comparisonScopes(List<Entry> entries) throws IOException {
        Map<String, ComparisonScope> result = new HashMap<>();
        try (Connection c = database.open(); PreparedStatement p = c.prepareStatement(
                "SELECT task_id,summaries FROM scan_run WHERE id=?")) {
            for (Entry entry : entries) {
                p.setString(1, entry.id());
                try (ResultSet r = p.executeQuery()) {
                    if (!r.next()) continue;
                    Set<String> urls = new TreeSet<>();
                    String json = r.getString(2);
                    Crawler.Summary[] summaries = json == null ? null : JSON.fromJson(json, Crawler.Summary[].class);
                    if (summaries != null) for (Crawler.Summary summary : summaries) {
                        if (summary.startUrl == null || summary.startUrl.isBlank()) continue;
                        String normalized = io.github.xunlian.util.UrlUtil.normalize(summary.startUrl);
                        if (normalized != null) urls.add(normalized);
                    }
                    result.put(entry.id(), new ComparisonScope(r.getString(1), Set.copyOf(urls)));
                }
            }
            return result;
        } catch (SQLException | JsonParseException ex) { throw new IOException("读取历史对比范围失败", ex); }
    }

    public void applyReviews(String id, List<LinkRecord> records) throws IOException {
        ManualReviewStore reviews = new ManualReviewStore(database);
        reviews.refresh();
        for (LinkRecord record : records) reviews.apply(record, id);
    }

    public Snapshot load(String id) throws IOException {
        try (Connection c = database.open()) {
            List<Crawler.Summary> summaries;
            try (PreparedStatement p =
                    c.prepareStatement("SELECT summaries FROM scan_run WHERE id=?")) {
                p.setString(1, id);
                try (ResultSet r = p.executeQuery()) {
                    if (!r.next()) throw new IOException("历史记录不存在");
                    String json = r.getString(1);
                    summaries =
                            json == null
                                    ? List.of()
                                    : Arrays.asList(JSON.fromJson(json, Crawler.Summary[].class));
                }
            }
            List<LinkRecord> records = new ArrayList<>();
            try (PreparedStatement p =
                    c.prepareStatement(
                            "SELECT content FROM scan_link WHERE run_id=? ORDER BY ordinal")) {
                p.setString(1, id);
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) records.add(JSON.fromJson(r.getString(1), LinkRecord.class));
                }
            }
            if (records.isEmpty()) {
                var checkpoint = new ScanCheckpointStore(database).load(id);
                if (checkpoint != null) { summaries = checkpoint.summaries(); records = checkpoint.records(); }
            }
            // 历史使用不可变快照，不用当前词库替换旧检测策略。
            DetectWordStore words = new DetectWordStore(database);
            for (Crawler.Summary summary : summaries)
                if (summary != null && summary.config != null)
                    words.resolveHistorical(summary.config.textDetection);
            applyReviews(id, records);
            return new Snapshot(summaries, records);
        } catch (SQLException | JsonParseException ex) {
            throw new IOException("读取历史结果失败", ex);
        }
    }
}
