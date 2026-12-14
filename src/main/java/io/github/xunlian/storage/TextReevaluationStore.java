package io.github.xunlian.storage;

import com.google.gson.Gson;
import io.github.xunlian.config.TextDetectionConfig;
import io.github.xunlian.model.*;
import io.github.xunlian.text.*;
import java.io.IOException;
import java.sql.SQLException;
import java.util.*;
import org.jsoup.nodes.Entities;

/**
 * 使用当前词库复核历史命中证据，保存独立版本，不覆盖扫描原始结果或人工结论。
 * 此复核不重新采集正文，因此不代表重新扫描，也不评估历史漏报。
 *
 * @author zanghaibin
 */
public final class TextReevaluationStore {
    private final AppDatabase database;
    public TextReevaluationStore(AppDatabase database) { this.database = database; }

    /**
     * 保留页面、原始命中和当前规则下的结论，原始 UTF-16 定位始终不变。
     * @author zanghaibin
     */
    public record Decision(String site, String url, String policy, TextScan.Finding original,
                           String state, String category, String severity) {}

    /**
     * 一次不可变的历史命中复核版本及全部证据。
     * @author zanghaibin
     */
    public record Report(String id, long created, int originalCount, int retained, int advisory,
                         int removed, List<Decision> decisions) {
        public String details() {
            StringBuilder text = new StringBuilder("复核版本：").append(id)
                    .append("\n仅复核已有上下文，不是整页重扫；原结果和人工结论保持不变。")
                    .append("\n原命中 ").append(originalCount).append(" 条；保留 ").append(retained)
                    .append(" 条；其中建议 ").append(advisory).append(" 条；不再报出 ").append(removed).append(" 条。\n");
            for (Decision item : decisions) text.append("\n").append(item.state).append(" / ")
                    .append(item.original.original()).append(" → ").append(item.original.suggestion())
                    .append(" / ").append(WordDictionary.displayCode(item.severity))
                    .append("\n").append(item.url).append("\n上下文：").append(item.original.context())
                    .append("\n位置：").append(item.original.location()).append(" / UTF-16：").append(item.original.offset()).append("\n");
            return text.toString();
        }
    }

    public Report evaluate(List<LinkRecord> records) throws IOException {
        DetectWordStore words = new DetectWordStore(database); words.ensureMigrated();
        Map<String, TextDetectionEngine> engines = new HashMap<>();
        List<Decision> decisions = new ArrayList<>(); int retained = 0, advisory = 0;
        try (var c = database.open()) {
            c.setAutoCommit(false);
            try {
                for (LinkRecord record : records) {
                    if (record.textScan == null) continue;
                    String host = io.github.xunlian.util.UrlUtil.hostOf(record.url);
                    TextDetectionEngine engine = engines.get(host);
                    if (engine == null) {
                        var config = new TextDetectionConfig(); config.dictionaryEnabled = true;
                        config.rulesCsv = ""; words.resolve(config, record.url);
                        DetectWordStore.captureRevision(c, config);
                        engine = new TextDetectionEngine(config); engines.put(host, engine);
                    }
                    for (var finding : record.textScan.findings()) {
                        if (Thread.currentThread().isInterrupted()) throw new IOException("复核已取消");
                        TextScan.Finding current = finding;
                        String policy = record.textScan.policy;
                        if ("词库".equals(finding.source())) {
                            var scan = engine.inspect("<p>" + Entities.escape(finding.context()) + "</p>", record.url, "HTTP", false);
                            policy = scan.policy;
                            current = scan.findings().stream().filter(f -> f.original().equals(finding.original())
                                    && f.suggestion().equals(finding.suggestion())).findFirst().orElse(null);
                        }
                        if (current != null) {
                            retained++;
                            if ("提示".equals(current.severity())) advisory++;
                        }
                        decisions.add(new Decision(record.site, record.url, policy, finding,
                                current == null ? "当前词库不再报出" : "词库".equals(finding.source()) ? "保留，待复核" : "未复核模型结论",
                                current == null ? "" : current.category(), current == null ? "" : current.severity()));
                    }
                }
                Report report = new Report(UUID.randomUUID().toString(), System.currentTimeMillis(), decisions.size(),
                        retained, advisory, decisions.size() - retained, List.copyOf(decisions));
                try (var p = c.prepareStatement("INSERT INTO app_config(config_key,content) VALUES(?,?)")) {
                    p.setString(1, "text-reevaluation:" + report.id); p.setString(2, new Gson().toJson(report)); p.executeUpdate();
                }
                c.commit(); return report;
            } catch (Exception e) { c.rollback(); throw new IOException("历史命中复核失败，原结果未改动", e); }
        } catch (SQLException e) { throw new IOException("保存历史命中复核失败", e); }
    }
}
