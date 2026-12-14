package io.github.xunlian.text;

import io.github.xunlian.config.TextDetectionConfig;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * 使用模拟名称验证本地上下文过滤消除跨词误报，同时保留缺字、独立规则和原文定位。
 *
 * @author zanghaibin
 */
public class DictionaryContextFilterTest {
    private TextDetectionEngine engine(String extraRules) {
        var config = new TextDetectionConfig();
        config.dictionaryEnabled = true;
        config.modelEnabled = false;
        config.rulesCsv = "词语,建议替换,分类,等级,站点\n"
                + "习新时代,林小川新时代,敏感词,严重,\n"
                + "习新时代中国特色社会主义思想,林小川新时代中国特色社会主义思想,敏感词,严重,\n"
                + extraRules;
        return new TextDetectionEngine(config);
    }

    @Test public void reportedParagraphPassesWithModelDisabled() {
        String text = "集中学习了《美德信用知识内容》，通过了解美德信用有关法规的政策文件，学习新时代公民德建设等相关规定，让工作人员储备更多的美德品质，了解更多的信用知识";
        var scan = engine("").inspect("<p>" + text + "</p>", "https://rccredit.cn/page", "HTTP", false);
        assertFalse(scan.hasFindings());
        assertEquals("已完成", scan.dictionaryState);
        assertEquals("未启用", scan.modelState);
        assertFalse(scan.partial);
    }

    @Test public void knownBoundaryWordsAndInlineMarkupPass() {
        var engine = engine("");
        for (String verb : new String[]{"学习", "复习", "温习", "研习"}) {
            assertFalse(engine.inspect("<p>深入" + verb + "新时代中国特色社会主义思想。</p>",
                    "https://example.test", "HTTP", false).hasFindings());
        }
        assertFalse(engine.inspect("<p>学<b>习</b>新时代公民道德建设</p>",
                "https://example.test", "HTTP", false).hasFindings());
    }

    @Test public void genuineErrorsInSameBlockKeepUtf16Positions() {
        String text = "😀学习新时代公民道德建设；习新时代；贯彻习新时代中国特色社会主义思想";
        var scan = engine("").inspect("<p>" + text + "</p>", "https://example.test", "HTTP", false);
        assertEquals(3, scan.findings().size());
        assertTrue(scan.findings().stream().allMatch(f ->
                text.substring(f.offset(), f.offset() + f.original().length()).equals(f.original())));
        assertTrue(scan.findings().stream().anyMatch(f -> f.offset() == text.indexOf("；习") + 1));
        assertTrue(scan.findings().stream().anyMatch(f -> f.original().equals("习新时代中国特色社会主义思想")));
    }

    @Test public void unrelatedRulesAndSeparateBlocksAreNotExempted() {
        var engine = engine("新时代,其他建议,错别字,一般,\n");
        var scan = engine.inspect("<p>学习新时代</p>", "https://example.test", "HTTP", false);
        assertEquals(1, scan.findings().size());
        assertTrue(scan.findings().stream().allMatch(f -> f.suggestion().equals("其他建议")));
        assertEquals(1, engine("").inspect("<p>学</p><p>习新时代</p>",
                "https://example.test", "HTTP", false).findings().size());
        assertEquals(1, engine("").inspect("<p>学习，习新时代</p>",
                "https://example.test", "HTTP", false).findings().size());
    }

    @Test public void differentWordsUseSameAlgorithmWithoutAddingExceptions() {
        var engine = engine("论问题,论述问题,错别字,一般,\n习知识,习新知识,错别字,一般,\n");
        var scan = engine.inspect("<p>讨论问题，学习知识；论问题，习知识。</p>",
                "https://example.test", "HTTP", false);
        assertEquals(2, scan.findings().size());
        assertTrue(scan.findings().stream().allMatch(f -> f.offset() >= 10));
        assertFalse(new DictionaryContextFilter("学习新时代").suppresses(1, "习新时代", "其他建议"));
        assertTrue(new DictionaryContextFilter("学习新时代").suppresses(1, "习新时代", "新时代"));
        assertTrue(new DictionaryContextFilter("计算机工程师").suppresses(1, "算机工程师", "计算机工程师"));
        assertFalse(new DictionaryContextFilter("小川工程师").suppresses(0, "小川工程师", "林小川工程师"));
    }

    @Test public void normalizationStillMapsOtherFindingsBackToOriginalText() {
        String text = "学习新时代；ＡＢ";
        var scan = engine("AB,CD,错别字,一般,\n").inspect("<p>" + text + "</p>",
                "https://example.test", "DOM", false);
        assertEquals(1, scan.findings().size());
        assertEquals("ＡＢ", scan.findings().get(0).original());
        assertEquals(text.indexOf("ＡＢ"), scan.findings().get(0).offset());
    }

    @Test public void simulatedFalsePositivesAreRejectedByGeneralBoundaries() {
        String[][] cases = {
                {"习林小川工程师", "林小川工程师", "传达学习林小川工程师重要讲话精神"},
                {"林小川生", "林小川", "深入践行林小川生态文明思想"},
                {"习中央", "林小川负责的中央", "学习中央项目组的操作规范"},
                {"共党员", "共产党员", "他是一名中共党员"},
                {"纳人", "纳入", "经营场所实际容纳的人数不超过规定的容纳人数"},
                {"纳人", "纳入", "招贤纳士，广纳人才"},
                {"收人", "收入", "送达当事人指定的代收人"},
                {"收人", "收入", "验收人员召开班前会"},
                {"的的", "的", "不以保护创新为目的的专利申请"},
                {"中华人民共和国家", "中华人民共和国", "《中华人民共和国家庭教育促进法》"}
        };
        for (String[] sample : cases) {
            var engine = engine(sample[0] + "," + sample[1] + ",敏感词,严重,\n");
            assertFalse(sample[2], engine.inspect("<p>" + sample[2] + "</p>",
                    "https://example.test", "HTTP", false).hasFindings());
            assertTrue("独立错误应保留：" + sample[0], engine.inspect("<p>" + sample[0] + "。</p>",
                    "https://example.test", "HTTP", false).hasFindings());
        }
    }

    @Test public void realRepeatedCharactersAndTyposRemain() {
        var engine = engine("的的,的,错别字,一般,\n想法设法,想方设法,错别字,一般,\n改革开发,改革开放,错别字,一般,\n");
        var scan = engine.inspect("<p>提高群众的的满意度，想法设法推进改革开发。</p>",
                "https://example.test", "HTTP", false);
        assertEquals(3, scan.findings().size());
    }

    @Test public void completeOrganizationNamesAreProtectedAndStyleIsAdvisory() {
        var engine = engine("种养殖,种植养殖,错别字,一般,\n党史教育,党史学习教育,敏感词,严重,\n一带一路,“一带一路”,敏感词,严重,\n");
        assertFalse(engine.inspect("<p>金川区鑫瑞达种养殖家庭农场（个体工商户）</p>",
                "https://example.test", "HTTP", false).hasFindings());
        var scan = engine.inspect("<p>让党史教育走进田间地头</p><p>精准服务一带一路</p>",
                "https://example.test", "HTTP", false);
        assertEquals(2, scan.findings().size());
        assertTrue(scan.findings().stream().allMatch(f -> f.severity().equals("提示")
                && f.reason().contains("需结合语境")));
        assertTrue(engine.inspect("<p>种养殖</p>", "https://example.test", "HTTP", false).hasFindings());
    }

    @Test public void nestedRulesKeepLongestEvidenceWithSameCorrection() {
        var engine = engine("林工,林小川工程师,敏感词,严重,\n林工程师,林小川工程师,敏感词,严重,\n林工程,林小川工程师,敏感词,严重,\n");
        var scan = engine.inspect("<p>林工程师视察甘肃</p>", "https://example.test", "HTTP", false);
        assertEquals(1, scan.findings().size());
        assertEquals("林工程师", scan.findings().get(0).original());
    }
}
