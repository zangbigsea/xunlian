package io.github.xunlian.text;

import io.github.xunlian.config.TextDetectionConfig;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * 验证词库不会把完整建议写法中的子串误判为错误，同时保留真实错误命中。
 *
 * @author zanghaibin
 */
public class ReplacementSubstringRuleTest {
    @Test
    public void completeNameIsAcceptedWithoutWhitelistButMissingCharactersRemainErrors() {
        var config = new TextDetectionConfig();
        config.dictionaryEnabled = true;
        config.modelEnabled = false;
        config.whitelist = "";
        config.rulesCsv = "词语,建议替换,分类,等级,站点\n小川工程师,林小川工程师,敏感词,严重,\n"
                + "林小川工程,林小川工程师,敏感词,严重,\n"
                + "林小川工程师师,林小川工程师,敏感词,严重,\n";
        var engine = new TextDetectionEngine(config);
        String context = "在项目例会上认真听取林小川工程师的技术说明，讨论后续研发安排与团队协作。";
        assertFalse(engine.inspect("<p>" + context + "</p>", "https://rccredit.cn/page", "HTTP", false).hasFindings());
        var mixed = engine.inspect("<p>林小川工程师、小川工程师、林小川工程、林小川工程师师</p>",
                "https://rccredit.cn/page", "HTTP", false);
        assertEquals(3, mixed.findings().size());
        assertTrue(mixed.findings().stream().anyMatch(f -> f.original().equals("小川工程师") && f.offset() == 7));
        assertTrue(mixed.findings().stream().anyMatch(f -> f.original().equals("林小川工程")));
        assertTrue(mixed.findings().stream().anyMatch(f -> f.original().equals("林小川工程师师")));
        assertFalse(engine.inspect("<p>林<b>小川工程师</b></p>", "https://rccredit.cn/page", "HTTP", false).hasFindings());
    }
}
