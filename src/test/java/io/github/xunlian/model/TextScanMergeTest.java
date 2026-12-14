package io.github.xunlian.model;

import org.junit.Test;
import static org.junit.Assert.*;

/**
 * 验证跨快照去重保留多次实际出现、替换差异及原始采集位置。
 *
 * @author zanghaibin
 */
public class TextScanMergeTest {
    private TextScan.Finding finding(String location, int offset, String suggestion) {
        return new TextScan.Finding("错别字", "一般", "错词", suggestion, "测试",
                "正文错词结束", location, offset, "词库");
    }

    @Test public void differentDomPathsMergeButRepeatedParagraphsKeepTheirMultiplicity() {
        var http = new TextScan();
        http.add(finding("HTTP / p:nth-child(1)", 2, "正词"));
        http.add(finding("HTTP / p:nth-child(2)", 2, "正词"));
        var dynamic = new TextScan();
        dynamic.add(finding("动态 DOM / div.text-tag:nth-child(1)", 3, "正词"));
        dynamic.add(finding("动态 DOM / div.text-tag:nth-child(2)", 3, "正词"));
        http.merge(dynamic);
        assertEquals(2, http.findings().size());
        assertEquals(2, http.locations(http.findings().get(0)).size());
        assertTrue(http.locations(http.findings().get(0)).stream().anyMatch(p -> p.contains("UTF-16偏移：3")));
        var more = new TextScan();
        for (int i = 1; i <= 3; i++) more.add(finding("动态 DOM / article > p:nth-child(" + i + ")", 2, "正词"));
        http.merge(more);
        assertEquals(3, http.findings().size());
    }

    @Test public void differentSuggestionsAndSeparateOccurrencesRemainIndependent() {
        var scan = new TextScan();
        scan.add(finding("HTTP / p", 2, "正词"));
        scan.add(finding("HTTP / p", 8, "正词"));
        var other = new TextScan();
        other.add(finding("动态 DOM / div", 2, "其他建议"));
        scan.merge(other);
        assertEquals(3, scan.findings().size());
    }
}
