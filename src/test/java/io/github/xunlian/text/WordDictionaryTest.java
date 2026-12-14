package io.github.xunlian.text;

import io.github.xunlian.config.TextDetectionConfig;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * 验证业务词库字段、红黑规则、格式兼容及检测模式互斥。
 *
 * @author zanghaibin
 */
public class WordDictionaryTest {
    @Test public void mockWhitelistProtectsCorrectTitleButKeepsStandaloneTypo() {
        var config = new TextDetectionConfig(); config.dictionaryEnabled = true;
        config.rulesCsv = "小川工程师,black,sensitive,林小川工程师,模拟名称,general\n"
                + "林小川工程师,red,,,,general\n";
        String text = "林小川工程师指出：要强化制度执行力。小川工程师指出。";
        var result = new TextDetectionEngine(config).inspect("<p>" + text + "</p>", "https://rccredit.cn/", "HTTP", false);
        var findings = result.findings().stream().filter(f -> f.original().equals("小川工程师")).toList();
        assertEquals(1, findings.size());
        assertEquals(text.lastIndexOf("小川工程师"), findings.get(0).offset());
        assertTrue(new TextDetectionEngine(config).inspect("<p>林小川工程师指出：要强化制度执行力。</p>", "https://rccredit.cn/", "HTTP", false).findings().isEmpty());
    }

    @Test public void whitelistProtectsOnlyContainedNormalizedMatches() {
        var config = new TextDetectionConfig(); config.dictionaryEnabled = true;
        config.rulesCsv = "BC,正词,错别字,提示,\nC错,正词,错别字,提示,\n";
        config.whitelist = "ABC";
        String text = "😀ＡＢＣ错 BC";
        var result = new TextDetectionEngine(config).inspect("<p>" + text + "</p>", "https://rccredit.cn/", "HTTP", false);
        assertEquals(2, result.findings().size());
        assertTrue(result.findings().stream().anyMatch(f -> f.original().equals("Ｃ错") && f.offset() == 4));
        assertTrue(result.findings().stream().anyMatch(f -> f.original().equals("BC") && f.offset() == 7));
    }

    @Test public void migratesLegacyWhitelistWithoutDuplicatingRules() {
        var cfg = new TextDetectionConfig();
        cfg.whitelist = "红路灯\n红路灯\n忽略词\n";
        assertTrue(cfg.migrateWhitelist()); assertEquals("", cfg.whitelist);
        assertFalse(cfg.migrateWhitelist());
        assertEquals(2, WordDictionary.parse(cfg.rulesCsv).stream().filter(r -> r.detectType().equals("red")
                && (r.word().equals("红路灯") || r.word().equals("忽略词"))).count());
        cfg.dictionaryEnabled = true;
        assertTrue(new TextDetectionEngine(cfg).inspect("<p>红路灯</p>", "https://example.test/", "HTTP", false).findings().isEmpty());
    }

    @Test public void seedsExistingConfigOnceAndKeepsCustomRules() throws Exception {
        var path = java.nio.file.Files.createTempDirectory(java.nio.file.Path.of("target"), "word-seed-").resolve("settings.properties");
        var store = new io.github.xunlian.storage.CrawlSettingsStore(path);
        var config = new io.github.xunlian.config.CrawlConfig();
        config.textDetection.rulesCsv = "红路灯,自定义建议,自定义分类,提示,\n";
        store.save(config);
        var loaded = store.load();
        var rules = WordDictionary.parse(loaded.textDetection.rulesCsv);
        assertEquals(3853, rules.size());
        assertEquals(3843, rules.stream().filter(r -> r.detectType().equals("black")).count());
        assertEquals(10, rules.stream().filter(r -> r.detectType().equals("red")).count());
        assertEquals("自定义建议", rules.get(0).replacement());
        loaded.textDetection.rulesCsv = WordDictionary.HEADER + "\n";
        store.save(loaded);
        assertTrue(WordDictionary.parse(store.load().textDetection.rulesCsv).isEmpty());
    }

    @Test public void defaultsFollowBusinessSchemaAndPreserveDescriptions() {
        var rules = WordDictionary.parse(WordDictionary.defaults());
        assertEquals(3853, rules.size());
        assertTrue(rules.stream().filter(r -> r.detectType().equals("black"))
                .allMatch(r -> r.category().equals("error") || r.severity().equals("提示")));
        assertEquals(rules.size(), rules.stream().map(WordDictionary.Rule::id).distinct().count());
        assertTrue(rules.stream().anyMatch(r -> r.word().equals("一愁莫展") && r.replacement().equals("一筹莫展")));
        assertTrue(rules.stream().anyMatch(r -> r.word().equals("榖梁传") && r.replacement().equals("悬梁刺股")));
        var first = rules.get(0);
        assertEquals("红路灯", first.word());
        assertEquals("black", first.detectType());
        assertEquals("error", first.category());
        assertEquals("general", first.severity());
        assertEquals("红路灯书写错误，建议改为红绿灯", first.description());
        assertEquals(rules, WordDictionary.parse(WordDictionary.export(rules)));
        var cfg = new TextDetectionConfig(); cfg.dictionaryEnabled = true;
        var result = new TextDetectionEngine(cfg).inspect("<p>红路灯</p>", "https://example.test/", "HTTP", false);
        assertEquals(1, result.findings().size());
        assertEquals(first.description(), result.findings().get(0).reason());
    }

    @Test public void redRulesSuppressBlackFindingsAndSixColumnTsvGetsStableIds() {
        String tsv = "红路灯\tblack\terror\t红绿灯\t建议说明\tgeneral\n"
                + "红路灯\tred\t\t\t允许使用\tgeneral\n";
        // 相同关键词可分别具有红、黑规则，ID 按完整规则生成。
        var rules = WordDictionary.parse(tsv);
        assertEquals(2, rules.size());
        assertEquals(rules, WordDictionary.parse(tsv));
        var cfg = new TextDetectionConfig(); cfg.dictionaryEnabled = true; cfg.rulesCsv = tsv;
        assertTrue(new TextDetectionEngine(cfg).inspect("<p>红路灯</p>", "https://example.test/", "HTTP", false).findings().isEmpty());
    }

    @Test public void legacyScopeAndQuotedFieldsSurviveExport() {
        var legacy = WordDictionary.parse("错词,正词,错别字,提示,example.test\n");
        assertEquals(legacy, WordDictionary.parse(WordDictionary.export(legacy)));
        var rule = new WordDictionary.Rule("123", "词", "black", "error", "建议", "说明,含逗号\n和换行", "general", "");
        assertEquals(List.of(rule), WordDictionary.parse(WordDictionary.export(List.of(rule))));
    }

    @Test public void acceptsCombinedModesAndRejectsOversizedFields() {
        var cfg = new TextDetectionConfig(); cfg.dictionaryEnabled = true; cfg.modelEnabled = true;
        cfg.endpoint = "https://model.test/chat/completions"; cfg.model = "test";
        cfg.validate();
        assertThrows(IllegalArgumentException.class, () -> WordDictionary.parse("词,black,error,建议," + "字".repeat(2001) + ",general"));
    }

    @Test public void parsesBeyondLegacyRuleLimitWithLinearDuplicateCheck() {
        StringBuilder csv = new StringBuilder(WordDictionary.HEADER + "\n");
        for (int i = 0; i < 10001; i++) csv.append("词").append(i).append(",black,error,正词,说明,general\n");
        assertEquals(10001, WordDictionary.parse(csv.toString()).size());
        assertThrows(IllegalArgumentException.class, () -> WordDictionary.parse(
                WordDictionary.HEADER + "\nid01,词甲,black,error,正词,说明,general\nid01,词乙,black,error,正词,说明,general\n"));
    }
}
