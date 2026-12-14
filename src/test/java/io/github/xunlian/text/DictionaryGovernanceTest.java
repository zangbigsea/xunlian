package io.github.xunlian.text;

import io.github.xunlian.config.TextDetectionConfig;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * 验证当前默认词库初始化、语境负例和正例检出，以及自定义规则的保留。
 *
 * @author zanghaibin
 */
public class DictionaryGovernanceTest {
    @Test public void normalLanguageDoesNotBecomeSpellingErrors() {
        var config = new TextDetectionConfig(); config.dictionaryEnabled = true;
        var engine = new TextDetectionEngine(config);
        String[] examples = {"政府网站标识码：3203000066", "极大地提高效率", "第三次申报",
                "部门业务领域之外的信息", "尤其是儿童", "国办发〔2024〕15号",
                "实现网上办、掌上办", "张大姐和张大爷", "今后会珍惜信用", "由其办理",
                "经营中要加强管理", "注入源源不断的动力", "可持续的发展模式",
                "为一年", "何为诚信", "江苏嘉禾科技有限公司", "2023年经开区培训",
                "把服务站建在门口", "只为办好想办法", "帮助企业渡过难关", "等不起",
                "一批具有代表性的企业", "率先在全省实施", "任务较重的地区", "我有所为",
                "自即日起", "把握好以下原则", "根据本规定", "共同的上一级部门",
                "便以各种理由拒绝", "他家院墙外", "设定单笔限额", "志愿者到田间地头",
                "不做无用功", "准确报出你的姓名", "从新的平台申请", "不贪、不信、不急",
                "据中信保统计", "过惩相当的原则", "一排排货架", "学得会、用得上", "初心的实践"};
        for (String example : examples) assertFalse(example, engine.inspect("<p>" + example + "</p>",
                "https://example.test/", "HTTP", false).hasFindings());
    }

    @Test public void trueErrorsAndUtf16EvidenceRemainWhileNameAdviceIsNotSevere() {
        var config = new TextDetectionConfig(); config.dictionaryEnabled = true;
        String text = "😀加强工作的的重视，安排布署，继续再接再励。";
        var scan = new TextDetectionEngine(config).inspect("<p>" + text + "</p>", "https://example.test/", "HTTP", false);
        for (String word : List.of("的的", "布署", "再接再励")) {
            var finding = scan.findings().stream().filter(f -> f.original().equals(word)).findFirst().orElseThrow();
            assertEquals(text.indexOf(word), finding.offset());
        }
        var advice = new TextDetectionEngine(config).inspect("<p>经开区宣传部承办活动</p>", "https://example.test/", "HTTP", false);
        assertTrue(advice.hasFindings());
        assertTrue(advice.findings().stream().allMatch(f -> "提示".equals(f.severity())));
    }

    @Test public void initializationUsesCurrentDefaultsAndPreservesCustomRules() {
        var config = new TextDetectionConfig();
        var custom = new WordDictionary.Rule("红路灯", "用户建议", "自定义", "提示", "");
        config.rulesCsv = WordDictionary.export(List.of(custom));
        assertTrue(config.initializeDictionary());
        var actual = WordDictionary.parse(config.rulesCsv);
        assertEquals(WordDictionary.parse(WordDictionary.defaults()).size(), actual.size());
        assertEquals(custom, actual.stream().filter(r -> r.word().equals("红路灯")).findFirst().orElseThrow());
        assertEquals(actual.size(), actual.stream().map(r -> r.word() + "\0" + r.detectType()).distinct().count());
        assertFalse(config.initializeDictionary());
    }

    @Test public void versionChangesPreserveSavedEditsAndExplicitlyEmptyDictionary() {
        var custom = new WordDictionary.Rule("虚构错词", "虚构正词", "自定义", "提示", "");
        var config = new TextDetectionConfig(); config.dictionarySeedVersion = 1;
        config.rulesCsv = WordDictionary.export(List.of(custom));
        assertTrue(config.initializeDictionary());
        assertEquals(List.of(custom), WordDictionary.parse(config.rulesCsv));
        assertEquals(DictionaryGovernance.VERSION, config.dictionarySeedVersion);
        assertFalse(config.initializeDictionary());
        config.dictionarySeedVersion = 1;
        config.rulesCsv = WordDictionary.HEADER + "\n";
        assertTrue(config.initializeDictionary());
        assertTrue(WordDictionary.parse(config.rulesCsv).isEmpty());
    }

    @Test public void detectionUsesExplicitRulesWithoutLegacySeedFiltering() {
        var config = new TextDetectionConfig(); config.dictionaryEnabled = true;
        config.rulesCsv = WordDictionary.export(List.of(
                new WordDictionary.Rule("虚构错词", "虚构正词", "错别字", "一般", "")));
        var scan = new TextDetectionEngine(config).inspect("<p>出现虚构错词</p>",
                "https://example.test/", "HTTP", false);
        assertTrue(scan.findings().stream().anyMatch(f -> f.original().equals("虚构错词")));
        assertEquals(WordDictionary.defaults(), new TextDetectionConfig().rulesCsv);
    }
}
