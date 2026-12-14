package io.github.xunlian.text;

import io.github.xunlian.config.TextDetectionConfig;
import io.github.xunlian.model.TextScan;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * 验证补引号词库规则能够区分已有配对引号和缺少引号的原文。
 *
 * @author zanghaibin
 */
public class QuotedDictionaryRuleTest {
    private final TextDetectionConfig config = new TextDetectionConfig();
    private TextScan scan(TextDetectionEngine engine, String html) {
        return engine.inspect(html, "https://rccredit.cn/page", "HTTP", false);
    }
    @Test public void quoteRuleIgnoresAlreadyQuotedOccurrencesWithoutWhitelist() {
        config.modelEnabled = false; config.dictionaryEnabled = true; config.whitelist = "";
        config.rulesCsv = "词语,建议替换,分类,等级,站点\n一带一路,“一带一路”,敏感词,严重,\n";
        var engine = new TextDetectionEngine(config);
        String context = "团联合主办的世界信用评级论坛上，中外人士就信用评级对世界经济的影响、“一带一路”资本与评级联通的新模式等议题展开讨论。";
        assertFalse(scan(engine, "<p>" + context + "</p>").hasFindings());
        assertFalse(scan(engine, "<p>“<b>一带一路</b>”与‘一带一路’及&quot;一带一路&quot;</p>").hasFindings());
        var result = scan(engine, "<p>“一带一路”、一带一路、“一带一路与一带一路”</p>");
        assertEquals(3, result.findings().size());
        assertEquals(7, result.findings().get(0).offset());
        config.rulesCsv += "一带一路战略,“一带一路”倡议,敏感词,严重,\n";
        assertTrue(scan(new TextDetectionEngine(config), "<p>“一带一路战略”</p>").findings().stream()
                .anyMatch(f -> f.original().equals("一带一路战略")));
    }

}
