package io.github.xunlian.report;

import io.github.xunlian.model.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.util.List;

import static io.github.xunlian.model.ScanComparisonTest.*;
import static org.junit.Assert.*;

/**
 * 验证对比导出保留方向、人工证据、空结果说明并防止 HTML 与表格公式注入。
 *
 * @author zanghaibin
 */
public class ComparisonExporterTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));

    @Test
    public void escapesEvidenceAndKeepsDirectionAndManualReview() throws Exception {
        LinkRecord r = new LinkRecord("=1+1", "https://example.test/<script>alert(1)</script>", true);
        r.status = 404;
        r.level = LinkRecord.Level.BROKEN;
        r.error = "<img src=x onerror=alert(1)>";
        ManualReview review = new ManualReview();
        review.runId = "";
        review.decision = "已忽略";
        review.note = "<script>bad()</script>";
        review.evidence = ManualReview.evidence(r);
        r.manualReview = review;
        var result = ScanComparison.compare(entry("before"), snapshot(), entry("after"), snapshot(r));
        var html = folder.newFile("compare.html");
        ComparisonExporter.html(html, result);
        String content = Files.readString(html.toPath());
        assertTrue(content.contains("基准："));
        assertTrue(content.contains("本次："));
        assertTrue(content.contains("已忽略"));
        assertFalse(content.contains("<script>bad()</script>"));
        assertFalse(content.contains("<img src=x"));
        assertTrue(content.contains("&lt;script&gt;bad()&lt;/script&gt;"));
        var csv = folder.newFile("compare.csv");
        ComparisonExporter.csv(csv, result);
        content = Files.readString(csv.toPath());
        assertTrue(content.contains("\"'=1+1\""));
        assertTrue(content.contains("覆盖与配置提示"));
    }

    @Test
    public void emptyCsvStillIdentifiesBothRunsAndCoverage() throws Exception {
        var result = ScanComparison.compare(entry("before"), snapshot(), entry("after"), snapshot());
        var file = folder.newFile("empty.csv");
        ComparisonExporter.csv(file, result);
        String text = Files.readString(file.toPath());
        assertTrue(text.contains("before"));
        assertTrue(text.contains("after"));
        assertTrue(text.contains("无异常变化记录"));
    }
}
