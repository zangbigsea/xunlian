package io.github.xunlian.storage;

import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.schedule.ScheduledTask;
import java.io.IOException;
import java.sql.*;
import java.util.*;

/**
 * 事务保存批量扫描断点及进度，完成历史与删除断点在同一数据库内协调。
 *
 * @author zanghaibin
 */
public final class ScanCheckpointStore {
    private static final com.google.gson.Gson JSON = ConfigJson.GSON;
    private final AppDatabase database;
    private volatile int lastChangedRecords;
    public int lastChangedRecords() { return lastChangedRecords; }

    private static String hash(String value) {
        try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    private static Batch metadata(Batch batch) {
        Batch meta = new Batch(); meta.runId = batch.runId; meta.savedAt = batch.savedAt;
        meta.currentIndex = batch.currentIndex; meta.paused = batch.paused; meta.recordsStoredSeparately = true;
        meta.scheduledTask(batch.scheduledTask());
        for (var p : batch.sites) {
            var m = new Crawler.Checkpoint(); m.config = p.config; m.summary = p.summary;
            m.httpJobs = p.httpJobs; m.browserUrls = p.browserUrls; m.parsedUrls = p.parsedUrls;
            m.textUrls = p.textUrls;
            m.renderedUrls = p.renderedUrls; m.slowPages = p.slowPages; m.rootHost = p.rootHost;
            m.contentSalt = p.contentSalt; m.recheckTargets = p.recheckTargets;
            m.recheckFailures = p.recheckFailures; m.recheckSourceId = p.recheckSourceId;
            m.savedRecordCount = p.records.size() + p.excluded.size(); meta.sites.add(m);
        }
        return meta;
    }
    public ScanCheckpointStore(AppDatabase database) { this.database = database; }
    public static ScanCheckpointStore defaultStore() { return new ScanCheckpointStore(AppDatabase.defaultDatabase()); }

    /**
     * 保存全批次原始配置、当前站点与已完成站点，恢复时继续同一历史记录。
     *
     * @author zanghaibin
     */
    public static final class Batch {
        public int version = 1;
        public boolean recordsStoredSeparately;
        public String runId;
        public long savedAt;
        public int currentIndex;
        public boolean paused;
        public List<Crawler.Checkpoint> sites = new ArrayList<>();
        public String scheduledId, scheduledName, scheduledNext, scheduledCron;
        public long scheduledInterval;
        public boolean scheduledEnabled, scheduledEmail;
        public List<String> scheduledUrls;
        public void scheduledTask(ScheduledTask task) {
            if (task == null) return;
            scheduledId = task.id(); scheduledName = task.name(); scheduledNext = task.nextRun().toString();
            scheduledCron = task.cronExpression(); scheduledInterval = task.intervalMinutes();
            scheduledEnabled = task.enabled(); scheduledEmail = task.emailNotification(); scheduledUrls = task.urls();
        }
        public ScheduledTask scheduledTask() {
            return scheduledId == null ? null : new ScheduledTask(scheduledId, scheduledName, scheduledUrls,
                    java.time.Instant.parse(scheduledNext), scheduledInterval, scheduledEnabled, scheduledCron, scheduledEmail);
        }
        public List<Crawler.Summary> summaries() {
            return sites.stream().map(p -> p.summary == null ? Crawler.pendingSummary(p.config, paused, false) : p.summary).toList();
        }
        public List<LinkRecord> records() {
            List<LinkRecord> all = new ArrayList<>();
            sites.forEach(p -> { all.addAll(p.records.values()); all.addAll(p.excluded.values()); });
            return all;
        }
    }

    public boolean save(Batch batch) throws IOException {
        validate(batch);
        batch.savedAt = System.currentTimeMillis();
        try (Connection c = database.open()) {
            c.setAutoCommit(false);
            try {
                for (var point : batch.sites) {
                    if (point.config != null) DetectWordStore.captureRevision(c, point.config.textDetection);
                    if (point.summary != null && point.summary.config != null)
                        DetectWordStore.captureRevision(c, point.summary.config.textDetection);
                }
                String payload = JSON.toJson(metadata(batch));
                // 锁定历史行，避免较晚完成的自动断点覆盖已结束任务。
                try (PreparedStatement p = c.prepareStatement("SELECT state FROM scan_run WHERE id=? FOR UPDATE")) {
                    p.setString(1, batch.runId);
                    try (ResultSet rows = p.executeQuery()) {
                        if (!rows.next() || !Set.of("检测中", "已暂停").contains(rows.getString(1))) {
                            c.rollback(); return false;
                        }
                    }
                }
                try (PreparedStatement p = c.prepareStatement("MERGE INTO scan_checkpoint(run_id,updated,payload) KEY(run_id) VALUES(?,?,?)")) {
                    p.setString(1, batch.runId); p.setLong(2, batch.savedAt); p.setString(3, payload); p.executeUpdate();
                }
                Map<String, String> old = new HashMap<>();
                try (PreparedStatement p = c.prepareStatement("SELECT record_id,digest FROM scan_checkpoint_link WHERE run_id=?")) {
                    p.setString(1, batch.runId);
                    try (ResultSet result = p.executeQuery()) { while (result.next()) old.put(result.getString(1), result.getString(2)); }
                }
                int changed = 0;
                try (PreparedStatement p = c.prepareStatement("MERGE INTO scan_checkpoint_link(run_id,record_id,site_index,record_key,excluded,digest,content) KEY(run_id,record_id) VALUES(?,?,?,?,?,?,?)")) {
                    for (int i = 0; i < batch.sites.size(); i++) {
                        var point = batch.sites.get(i);
                        for (boolean excluded : new boolean[] {false, true}) {
                            var records = excluded ? point.excluded : point.records;
                            for (var entry : records.entrySet()) {
                                String key = entry.getKey();
                                String id = hash(i + "\0" + excluded + "\0" + key);
                                String content = Crawler.serializeCheckpointRecord(entry.getValue());
                                String digest = hash(content);
                                if (digest.equals(old.remove(id))) continue;
                                p.setString(1, batch.runId);
                                p.setString(2, id);
                                p.setInt(3, i);
                                p.setString(4, key);
                                p.setBoolean(5, excluded);
                                p.setString(6, digest);
                                p.setString(7, content);
                                p.addBatch();
                                if (++changed % 500 == 0) p.executeBatch();
                            }
                        }
                    }
                    p.executeBatch();
                }
                try (PreparedStatement p = c.prepareStatement("DELETE FROM scan_checkpoint_link WHERE run_id=? AND record_id=?")) {
                    int removedCount = 0;
                    for (String removed : old.keySet()) {
                        p.setString(1, batch.runId);
                        p.setString(2, removed);
                        p.addBatch();
                        if (++removedCount % 500 == 0) p.executeBatch();
                    }
                    p.executeBatch();
                }
                try (PreparedStatement p = c.prepareStatement("UPDATE scan_run SET state=?,checked=?,broken=?,warn=?,summaries=? WHERE id=?")) {
                    p.setString(1, batch.paused ? "已暂停" : "检测中");
                    p.setInt(2, batch.summaries().stream().mapToInt(s -> s.checked).sum());
                    p.setInt(3, batch.summaries().stream().mapToInt(s -> s.broken).sum());
                    p.setInt(4, batch.summaries().stream().mapToInt(s -> s.warn).sum());
                    p.setString(5, JSON.toJson(batch.summaries())); p.setString(6, batch.runId); p.executeUpdate();
                }
                ScanHistoryStore.saveFindingCounts(c, batch.runId, batch.records());
                c.commit(); lastChangedRecords = changed; return true;
            } catch (Exception ex) {
                c.rollback(); throw new IOException("保存扫描断点失败", ex);
            }
        } catch (SQLException ex) { throw new IOException("保存扫描断点失败", ex); }
    }

    public Batch load(String id) throws IOException {
        try (Connection c = database.open(); PreparedStatement p = c.prepareStatement("SELECT payload FROM scan_checkpoint WHERE run_id=?")) {
            p.setString(1, id);
            try (ResultSet rows = p.executeQuery()) {
                if (!rows.next()) return null;
                try {
                    Batch batch = JSON.fromJson(rows.getString(1), Batch.class);
                    if (batch.recordsStoredSeparately) {
                        try (PreparedStatement records = c.prepareStatement("SELECT site_index,record_key,excluded,content,digest,record_id FROM scan_checkpoint_link WHERE run_id=?")) {
                            records.setString(1, id);
                            try (ResultSet values = records.executeQuery()) {
                                while (values.next()) {
                                    int site = values.getInt(1);
                                    if (site < 0 || site >= batch.sites.size()) throw new IllegalArgumentException("断点站点编号无效");
                                    String content = values.getString(4);
                                    if (!hash(content).equals(values.getString(5)) || !hash(site + "\0" + values.getBoolean(3) + "\0" + values.getString(2)).equals(values.getString(6)))
                                        throw new IllegalArgumentException("断点明细校验失败");
                                    var point = batch.sites.get(site);
                                    (values.getBoolean(3) ? point.excluded : point.records).put(values.getString(2), JSON.fromJson(values.getString(4), LinkRecord.class));
                                }
                            }
                        }
                        for (var point : batch.sites) if (point.savedRecordCount != point.records.size() + point.excluded.size())
                            throw new IllegalArgumentException("断点明细不完整");
                    }
                    validate(batch);
                    if (!id.equals(batch.runId)) throw new IllegalArgumentException("断点任务编号不匹配");
                    // 恢复扫描时必须使用原策略，不能在断点中途切换词库。
                    DetectWordStore words = new DetectWordStore(database);
                    for (Crawler.Checkpoint point : batch.sites)
                        if (point != null && point.config != null)
                            words.resolveCheckpoint(point.config.textDetection);
                    return batch;
                } catch (RuntimeException ex) { throw new IOException("扫描断点损坏或版本不兼容，原数据已保留", ex); }
            }
        } catch (SQLException ex) { throw new IOException("读取扫描断点失败", ex); }
    }

    public void claim(String id) throws IOException {
        try (Connection c = database.open(); PreparedStatement p = c.prepareStatement(
                "UPDATE scan_run SET state='检测中' WHERE id=? AND state IN ('已暂停','异常中断（可恢复）') AND EXISTS(SELECT 1 FROM scan_checkpoint WHERE run_id=?)")) {
            p.setString(1, id); p.setString(2, id);
            if (p.executeUpdate() != 1) throw new IOException("该任务没有可恢复断点，或已经在运行");
        } catch (SQLException ex) { throw new IOException("领取扫描断点失败", ex); }
    }

    public void release(String id) throws IOException {
        try (Connection c = database.open(); PreparedStatement p = c.prepareStatement(
                "UPDATE scan_run SET state='异常中断（可恢复）' WHERE id=? AND state='检测中' AND EXISTS(SELECT 1 FROM scan_checkpoint WHERE run_id=?)")) {
            p.setString(1, id); p.setString(2, id); p.executeUpdate();
        } catch (SQLException ex) { throw new IOException("保留可恢复状态失败", ex); }
    }

    private static void validate(Batch b) {
        if (b == null || b.version != 1 || b.runId == null || b.sites == null || b.sites.isEmpty()
                || b.currentIndex < -1 || b.currentIndex >= b.sites.size())
            throw new IllegalArgumentException("扫描断点结构无效");
        b.scheduledTask();
        for (Crawler.Checkpoint p : b.sites) {
            if (p == null || p.config == null || p.config.startUrl == null || p.records == null
                    || p.excluded == null || p.httpJobs == null || p.browserUrls == null
                    || p.parsedUrls == null || p.renderedUrls == null || p.slowPages == null
                    || io.github.xunlian.util.UrlUtil.normalize(p.config.startUrl) == null)
                throw new IllegalArgumentException("站点断点缺少配置或任务边界");
            if (!p.records.isEmpty() && p.summary == null) throw new IllegalArgumentException("断点缺少结果汇总");
            if (p.contentSalt != null && p.contentSalt.isBlank()) throw new IllegalArgumentException("断点指纹盐无效");
            for (LinkRecord r : p.records.values())
                if (r == null || io.github.xunlian.util.UrlUtil.normalize(r.url) == null)
                    throw new IllegalArgumentException("断点链接记录无效");
            CrawlSettingsStore.validate(p.config);
        }
    }
}
