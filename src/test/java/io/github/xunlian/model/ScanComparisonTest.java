package io.github.xunlian.model;

import io.github.xunlian.storage.ScanHistoryStore;
import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.config.CrawlConfig;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

/**
 * 验证历史对比的请求身份隔离与恢复证据边界，防止缺失或不完整检测被视为整改成功。
 *
 * @author zanghaibin
 */
public class ScanComparisonTest {
    @Test public void textRecoveryRequiresSamePolicyAndCompleteDetection() {
        var cfg = new io.github.xunlian.config.TextDetectionConfig(); cfg.dictionaryEnabled = true; cfg.rulesCsv += "错词,正词,错别字,提示,\n";
        var engine = new io.github.xunlian.text.TextDetectionEngine(cfg);
        var old = record("a",200); var next = record("a",200);
        old.textScan = engine.inspect("<p>错词</p>", old.url, "HTTP", false);
        assertEquals(1,compare(snapshot(old),snapshot(next)).count(ScanComparison.Outcome.UNCOVERED));
        next.textScan = engine.inspect("<p>正常文本</p>", next.url, "HTTP", false);
        assertEquals(1,compare(snapshot(old),snapshot(next)).count(ScanComparison.Outcome.RECOVERED));
        next.textScan.partial = true;
        assertEquals(1,compare(snapshot(old),snapshot(next)).count(ScanComparison.Outcome.UNCOVERED));
        cfg.whitelist = "错词";
        next.textScan = new io.github.xunlian.text.TextDetectionEngine(cfg).inspect("<p>正常文本</p>", next.url, "HTTP", false);
        assertEquals(1,compare(snapshot(old),snapshot(next)).count(ScanComparison.Outcome.UNCOVERED));
    }
    public static ScanHistoryStore.Entry entry(String id) { return new ScanHistoryStore.Entry(id,id,"manual",1000,"已完成",3,1,1); }
    private LinkRecord record(String path, int status) {
        LinkRecord r = new LinkRecord("example.test", "https://example.test/" + path, true);
        r.status=status; r.level=status==200?LinkRecord.Level.OK:LinkRecord.Level.BROKEN; r.error=status==200?"正常":"页面不存在"; return r;
    }
    public static ScanHistoryStore.Snapshot snapshot(LinkRecord... records) {
        Crawler.Summary s = new Crawler.Summary(); s.site="example.test"; s.startUrl="https://example.test/";
        s.finished=true; s.config=new CrawlConfig(); s.config.startUrl=s.startUrl;
        return new ScanHistoryStore.Snapshot(List.of(s), List.of(records));
    }
    private ScanComparison.Result compare(ScanHistoryStore.Snapshot a, ScanHistoryStore.Snapshot b) {
        return ScanComparison.compare(entry("before"),a,entry("after"),b);
    }
    @Test public void classifiesUnionAndKeepsOriginalSnapshots() {
        var a=record("fixed",404); var b=record("fixed",200);
        var result=compare(snapshot(a,record("same",404),record("missing",404)),snapshot(b,record("same",500),record("new",404)));
        for (var outcome:ScanComparison.Outcome.values()) assertEquals(1,result.count(outcome));
        assertEquals(404,a.status); assertEquals(LinkRecord.Level.OK,b.level);
        assertTrue(result.rows().stream().filter(r->r.outcome()==ScanComparison.Outcome.NEW).findFirst().orElseThrow().reason().contains("不能断言"));
    }
    @Test public void pendingExcludedTimeoutAndUnreproducedNeverRecover() {
        for (String state:List.of("pending","excluded","timeout","missingNetwork")) {
            LinkRecord current=record("a",200);
            if(state.equals("pending"))current.level=LinkRecord.Level.PENDING;
            if(state.equals("excluded"))current.level=LinkRecord.Level.SKIPPED;
            if(state.equals("timeout")){current.status=-1;current.level=LinkRecord.Level.BROKEN;current.error="连接超时";}
            if(state.equals("missingNetwork"))current.recheckOutcome="未复现，需人工确认";
            assertEquals(1,compare(snapshot(record("a",404)),snapshot(current)).count(ScanComparison.Outcome.UNCOVERED));
        }
    }
    @Test public void sensitiveIssueNeedsCompleteContentInspection() {
        LinkRecord old=record("a",200); old.level=LinkRecord.Level.WARN; old.contentScan=new ContentScan();old.contentScan.inspect("13812345678","正文");
        LinkRecord next=record("a",200);
        assertEquals(1,compare(snapshot(old),snapshot(next)).count(ScanComparison.Outcome.UNCOVERED));
        next.contentScan=new ContentScan(); next.contentScan.inspect("普通正文","正文"); next.contentScan.partial=true;
        assertEquals(1,compare(snapshot(old),snapshot(next)).count(ScanComparison.Outcome.UNCOVERED));
        next.contentScan.partial=false;
        assertEquals(1,compare(snapshot(old),snapshot(next)).count(ScanComparison.Outcome.RECOVERED));
        next.contentDetectionEnabled=false;
        assertEquals(1,compare(snapshot(old),snapshot(next)).count(ScanComparison.Outcome.UNCOVERED));
    }
    @Test public void summaryDynamicFailuresParticipateAndRequireComparableCompleteRender() {
        LinkRecord old=record("a",200),next=record("a",200);
        var a=snapshot(old); var b=snapshot(next);a.summaries().get(0).renderFailures=Map.of(old.url,"翻页超时");
        assertEquals(1,compare(a,b).count(ScanComparison.Outcome.UNCOVERED));
        next.dynamicState="在本次范围内完成";
        assertEquals(1,compare(a,b).count(ScanComparison.Outcome.RECOVERED));
        b.summaries().get(0).config.maxPaginationClicks=1;
        var changed=compare(a,b);assertEquals(1,changed.count(ScanComparison.Outcome.UNCOVERED));
        assertTrue(changed.notices().stream().anyMatch(n->n.contains("自动翻页上限")));
        var absent=snapshot();absent.summaries().get(0).renderFailures=Map.of(old.url,"导航失败");
        assertEquals(1,compare(absent,snapshot()).count(ScanComparison.Outcome.UNCOVERED));
    }
    @Test public void matchingSeparatesSitesMethodsAndNetworkRequestsAndDoesNotMergeAliases() {
        LinkRecord old=record("a",404),next=record("a",200);
        next.browserNetwork=true;next.requestMethod="POST";next.requestType="XHR";
        assertEquals(1,compare(snapshot(old),snapshot(next)).count(ScanComparison.Outcome.UNCOVERED));
        old.browserNetwork=true;old.requestMethod="GET";old.requestType="XHR";
        assertEquals(1,compare(snapshot(old),snapshot(next)).count(ScanComparison.Outcome.UNCOVERED));
        var external=new LinkRecord("another.test",old.url,true);external.status=200;external.level=LinkRecord.Level.OK;
        assertEquals(1,compare(snapshot(old),snapshot(external)).count(ScanComparison.Outcome.UNCOVERED));
        old=record("a?utm=1",404);next=record("a",200);next.urlAliases.add(old.url);
        assertEquals(1,compare(snapshot(old),snapshot(next)).count(ScanComparison.Outcome.UNCOVERED));
    }
    @Test public void duplicatesAndManualDecisionsCannotProveRecovery() {
        var old=record("a",404);var next=record("a",404);
        next.manualReview=new ManualReview();next.manualReview.decision="已标记误报";
        assertEquals(1,compare(snapshot(old),snapshot(next)).count(ScanComparison.Outcome.PERSISTENT));
        assertEquals(1,compare(snapshot(old,record("a",200)),snapshot(record("a",200))).count(ScanComparison.Outcome.UNCOVERED));
    }
    @Test public void emptyLegacyAndReversedDirectionAreExplained() {
        var empty=new ScanHistoryStore.Snapshot(List.of(),List.of());assertTrue(compare(empty,empty).rows().isEmpty());
        var s=snapshot();s.summaries().get(0).config=null;s.summaries().get(0).recheckSourceId="source";
        assertTrue(compare(s,snapshot()).notices().stream().anyMatch(n->n.contains("配置快照缺失")));
        assertTrue(compare(s,snapshot()).notices().stream().anyMatch(n->n.contains("异常复查")));
        var newer=new ScanHistoryStore.Entry("new","new","manual",2000,"部分完成",0,0,0);
        var reversed=ScanComparison.compare(newer,s,entry("old"),snapshot());
        assertTrue(reversed.notices().stream().anyMatch(n->n.contains("早于基准")));
        assertThrows(IllegalArgumentException.class,()->ScanComparison.compare(newer,s,newer,s));
    }
}
