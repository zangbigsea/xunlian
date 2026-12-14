package io.github.xunlian.storage;

import com.google.gson.Gson;
import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.model.TextScan;
import io.github.xunlian.text.TextDetectionEngine;
import java.io.IOException;
import java.util.*;

/**
 * 按站点、页面、检测策略及正文指纹持久化逐条校对复核，证据变化后自动回到待复核。
 *
 * @author zanghaibin
 */
public final class TextReviewStore {
    private final AppDatabase database;
    private final Map<String, String> cache = new LinkedHashMap<>(256, 0.75f, true);
    public TextReviewStore(AppDatabase database) { this.database = database; }
    private static String key(LinkRecord record, TextScan.Finding finding) {
        return "text-review:" + TextDetectionEngine.hash(new Gson().toJson(List.of(record.site, record.url,
                record.textScan.policy, new TreeSet<>(record.textScan.snapshots), finding)));
    }
    public String decision(LinkRecord record, TextScan.Finding finding) throws IOException {
        String key = key(record, finding);
        if (!cache.containsKey(key)) {
            if (cache.size() >= 4096) cache.remove(cache.keySet().iterator().next());
            cache.put(key, Objects.toString(database.read(key), "待复核"));
        }
        return cache.get(key);
    }
    public void save(LinkRecord record, TextScan.Finding finding, String decision) throws IOException {
        saveAll(List.of(new Target(record, finding)), decision);
    }

    /**
     * 指定一次复核实际作用的页面和命中证据。
     * @author zanghaibin
     */
    public record Target(LinkRecord record, TextScan.Finding finding) {}

    /** 同模板批量复核原子提交；缓存只在事务成功后更新。 */
    public void saveAll(List<Target> targets, String decision) throws IOException {
        if (!Set.of("确认问题", "误报", "待复核").contains(decision)) throw new IllegalArgumentException("复核结论无效");
        List<String> keys = targets.stream().map(t -> key(t.record, t.finding)).distinct().toList();
        try (var c = database.open()) {
            c.setAutoCommit(false);
            try (var p = c.prepareStatement("MERGE INTO app_config(config_key,content) KEY(config_key) VALUES(?,?)")) {
                for (String key : keys) { p.setString(1, key); p.setString(2, decision); p.addBatch(); }
                p.executeBatch(); c.commit();
            } catch (Exception e) { c.rollback(); throw new IOException("保存复核结论失败", e); }
        } catch (java.sql.SQLException e) { throw new IOException("保存复核结论失败", e); }
        for (String key : keys) {
            if (cache.size() >= 4096) cache.remove(cache.keySet().iterator().next());
            cache.put(key, decision);
        }
    }
}
