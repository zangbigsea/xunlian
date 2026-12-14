package io.github.xunlian.storage;

import com.google.gson.Gson;
import io.github.xunlian.model.*;
import java.io.IOException;
import java.sql.*;
import java.util.*;

/**
 * 持久化人工处理规则及操作流水，通过内存索引匹配结果，不改变扫描队列和自动结论。
 *
 * @author zanghaibin
 */
public final class ManualReviewStore {
    private static final ManualReviewStore DEFAULT = new ManualReviewStore(AppDatabase.defaultDatabase());
    private final AppDatabase database;
    private final Gson json = new Gson();
    private volatile Map<String, ManualReview> rules = Map.of();
    public ManualReviewStore(AppDatabase database) { this.database = database; }
    public static ManualReviewStore defaultStore() { return DEFAULT; }

    public synchronized void refresh() throws IOException {
        Map<String, ManualReview> loaded = new HashMap<>();
        try (Connection c = database.open(); Statement s = c.createStatement();
                ResultSet rs = s.executeQuery("SELECT content FROM manual_review")) {
            while (rs.next()) {
                ManualReview review = json.fromJson(rs.getString(1), ManualReview.class);
                loaded.put(review.key + ":" + review.runId, review);
            }
            rules = Map.copyOf(loaded);
        } catch (SQLException | RuntimeException ex) { throw new IOException("读取人工处理规则失败", ex); }
    }

    public void apply(LinkRecord record, String runId) {
        if (rules.isEmpty()) { record.manualReview = null; return; }
        String key = ManualReview.key(record);
        ManualReview review = rules.get(key + ":" + Objects.toString(runId, ""));
        // 本次规则（包括撤销记录）优先，防止撤销后意外重新套用长期规则。
        if (review == null) review = rules.get(key + ":");
        record.manualReview = review;
    }

    public synchronized void forgetHistoryRules() {
        Map<String, ManualReview> kept = new HashMap<>();
        rules.forEach((key, value) -> { if (value.runId.isEmpty()) kept.put(key, value); });
        rules = Map.copyOf(kept);
    }

    public synchronized void forgetRunRules(String runId) {
        if (runId == null || runId.isEmpty()) return;
        Map<String, ManualReview> kept = new HashMap<>();
        rules.forEach((key, value) -> { if (!runId.equals(value.runId)) kept.put(key, value); });
        rules = Map.copyOf(kept);
    }

    public List<ManualReview> list() {
        return rules.values().stream().sorted(Comparator.comparingLong((ManualReview r) -> r.updatedAt).reversed()).toList();
    }

    public synchronized void revoke(ManualReview selected, String note) throws IOException {
        String comment = normalizeNote(note);
        ManualReview current = rules.get(selected.key + ":" + selected.runId);
        if (current == null) throw new IOException("规则不存在，请刷新后重试");
        ManualReview revoked = json.fromJson(json.toJson(current), ManualReview.class);
        revoked.revoked = true; revoked.updatedAt = System.currentTimeMillis(); revoked.note = comment;
        persist(revoked);
    }

    public synchronized void save(LinkRecord record, String runId, String decision,
            String note, long expiresAt, boolean revoked) throws IOException {
        if (!Set.of("已确认问题", "已标记误报", "已忽略").contains(decision))
            throw new IllegalArgumentException("未知人工判断");
        String comment = normalizeNote(note);
        if (!revoked && expiresAt != 0 && expiresAt <= System.currentTimeMillis())
            throw new IllegalArgumentException("有效期必须晚于当前时间");
        ManualReview review = new ManualReview();
        review.key = ManualReview.key(record); review.runId = Objects.toString(runId, "");
        review.site = record.site; review.url = record.url;
        review.method = Objects.toString(record.requestMethod, "GET");
        review.decision = decision; review.note = comment;
        review.evidence = ManualReview.evidence(record); review.updatedAt = System.currentTimeMillis();
        review.expiresAt = expiresAt; review.revoked = revoked;
        if (revoked) {
            ManualReview prior = rules.get(review.key + ":" + review.runId);
            if (prior != null) { review.decision = prior.decision; review.evidence = prior.evidence; }
        }
        persist(review);
        record.manualReview = review;
    }

    private static String normalizeNote(String note) {
        if (note != null && note.length() > 2000) throw new IllegalArgumentException("备注最多 2000 字，可留空");
        return ContentScan.redact(Objects.toString(note, "").trim());
    }

    private void persist(ManualReview review) throws IOException {
        String content = json.toJson(review);
        try (Connection c = database.open()) {
            c.setAutoCommit(false);
            try (PreparedStatement p = c.prepareStatement("MERGE INTO manual_review(rule_key,run_id,content) KEY(rule_key,run_id) VALUES(?,?,?)");
                    PreparedStatement audit = c.prepareStatement("INSERT INTO manual_review_event(id,rule_key,run_id,content) VALUES(?,?,?,?)")) {
                p.setString(1, review.key); p.setString(2, review.runId); p.setString(3, content); p.executeUpdate();
                audit.setString(1, UUID.randomUUID().toString()); audit.setString(2, review.key);
                audit.setString(3, review.runId); audit.setString(4, content); audit.executeUpdate();
                c.commit();
            } catch (SQLException ex) { c.rollback(); throw ex; }
        } catch (SQLException ex) { throw new IOException("保存人工处理失败", ex); }
        Map<String, ManualReview> updated = new HashMap<>(rules);
        updated.put(review.key + ":" + review.runId, review); rules = Map.copyOf(updated);
    }
}
