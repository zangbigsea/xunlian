package io.github.xunlian.model;

import static org.junit.Assert.*;
import org.junit.Test;

/**
 * 验证完整源码、转义、身份证日期与校验码、重复合并、边界及脱敏保存上限。
 *
 * @author zanghaibin
 */
public class ContentScanTest {
    @Test public void findsHiddenAttributesCommentsScriptsAndEscapedValues() {
        ContentScan scan = new ContentScan();
        scan.inspect("<input type='hidden' value='11010519491231002X'>"
                + "<!-- 13800138000 --><script>var p='\\u0031\\u0033\\u0039\\u0030\\u0030\\u0031\\u0033\\u0039\\u0030\\u0030\\u0030';</script>"
                + "<span hidden data-p='&#49;&#51;&#56;00138000'></span>", "源码");
        assertTrue(scan.summary(), scan.hasFindings());
        assertTrue(scan.summary().contains("身份证号 1 个，手机号 2 个"));
        assertTrue(scan.details().contains("校验码通过"));
        assertTrue(scan.details().contains("138****8000"));
        assertFalse(scan.details().contains("11010519491231002X"));
        assertFalse(scan.details().contains("13800138000"));
    }

    @Test public void rejectsImpossibleDatesAndLongerNumberSubstrings() {
        ContentScan scan = new ContentScan();
        scan.inspect("11010520230230002X 11010529991231002X 9138001380001 123456789012345678901", "源码");
        assertFalse(scan.details(), scan.hasFindings());
    }

    @Test public void rejectsChecksumFailuresAndIgnoresLabeledLegacyId() {
        ContentScan scan = new ContentScan();
        scan.inspect("110105194912310020 身份证：110105491231002 +86 13800138000", "源码");
        assertTrue(scan.summary().contains("身份证号 0 个，手机号 1 个"));
        assertFalse(scan.details().contains("校验码未通过"));
        assertFalse(scan.details().contains("15位身份证号特征"));
        ContentScan legacy = new ContentScan();
        legacy.inspect("<idCard>110105491231002</idCard> 身份证：110105491231002", "源码");
        assertFalse(legacy.details(), legacy.hasFindings());
    }

    @Test public void rejectsReportedBusinessNumbersAndInvalidAddressCodes() {
        for (String value : new String[] {"320000202103231023", "320000202103231024",
                withChecksum("32000020210323102"), withChecksum("99010519491231002"),
                withChecksum("11010019491231002"), withChecksum("11010520230230002"),
                withChecksum("11010529991231002"), withChecksum("11010519491231000"),
                "110105491231002"}) {
            ContentScan scan = new ContentScan();
            scan.inspect("{\"businessCode\":\"" + value + "\"}", "XHR 响应");
            assertFalse(value + " -> " + scan.details(), scan.hasFindings());
        }
    }

    @Test public void rejectsEveryIncorrectCheckDigitButAcceptsValidUpperAndLowercaseX() {
        for (char digit : "0123456789".toCharArray()) {
            ContentScan scan = new ContentScan();
            scan.inspect("11010519491231002" + digit, "源码");
            assertFalse(scan.details(), scan.hasFindings());
        }
        for (String value : new String[] {"11010519491231002X", "11010519491231002x"}) {
            ContentScan scan = new ContentScan();
            scan.inspect("<input hidden value='" + value + "'>", "源码");
            assertTrue(scan.details(), scan.hasFindings());
        }
    }

    private static String withChecksum(String prefix) {
        int[] weights = {7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2};
        int sum = 0;
        for (int i = 0; i < 17; i++) sum += (prefix.charAt(i) - '0') * weights[i];
        return prefix + "10X98765432".charAt(sum % 11);
    }

    @Test public void deduplicatesSnapshotsButCountsDifferentNumbersWithSameMask() {
        ContentScan scan = new ContentScan(), dom = new ContentScan();
        scan.inspect("13800138000 13811118000", "HTTP");
        dom.inspect("13800138000 13811118000", "DOM");
        scan.merge(dom);
        assertTrue(scan.summary().contains("手机号 2 个"));
    }

    @Test public void ignoresPhonePrefixInsideReportedXmlIdentifier() {
        String xml = "<list><id>14781078520a43879b96c1f98640da7d</id>"
                + "<name>徐州市徐庄镇卫生院</name><code>12320323466653855U</code></list>";
        ContentScan scan = new ContentScan();
        scan.inspect(xml, "浏览器 XHR 响应正文");
        assertFalse(scan.details(), scan.hasFindings());
        assertEquals(xml, ContentScan.redact(xml));
    }

    @Test public void rejectsNumbersEmbeddedInAsciiIdentifiersEvenAfterDecoding() {
        for (String value : new String[] {
                "a14781078520", "14781078520a", "_14781078520", "14781078520_",
                "x11010519491231002X", "11010519491231002Xf", "110105491231002a",
                "a8614781078520", "14781078520\\u0061", "14781078520&#97;"}) {
            ContentScan scan = new ContentScan();
            scan.inspect(value, "源码");
            assertFalse(value + " -> " + scan.details(), scan.hasFindings());
        }
    }

    @Test public void stillFindsStandalonePhonesInChineseXmlJsonAndHiddenAttributes() {
        for (String value : new String[] {
                "手机号14781078520请联系", "<phone>14781078520</phone>",
                "{\"phone\":\"14781078520\"}", "<input hidden value='14781078520'>",
                "联系电话：+86 14781078520。", "(8614781078520)", "tel:+8614781078520"}) {
            ContentScan scan = new ContentScan();
            scan.inspect(value, "源码");
            assertTrue(value + " -> " + scan.details(), scan.hasFindings());
            assertTrue(scan.details().contains("147****8520"));
        }
    }

    @Test public void boundsEvidenceAndMasksDiagnosticSnippets() {
        ContentScan scan = new ContentScan();
        StringBuilder numbers = new StringBuilder();
        for (int i = 0; i < 150; i++) numbers.append(13800000000L + i).append(' ');
        scan.inspect(numbers.toString(), "源码");
        assertTrue(scan.partial);
        assertTrue(scan.summary().contains("手机号 100 个"));
        String masked = ContentScan.redact("<script>13800138000 11010519491231002X</script>");
        assertFalse(masked.contains("13800138000"));
        assertFalse(masked.contains("11010519491231002X"));
    }
}
