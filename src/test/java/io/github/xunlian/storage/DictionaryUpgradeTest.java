package io.github.xunlian.storage;

import io.github.xunlian.text.*;
import io.github.xunlian.config.CrawlConfig;
import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.model.*;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * 验证词库初始化保留用户配置、历史不可变快照和命中复核版本。
 *
 * @author zanghaibin
 */
public class DictionaryUpgradeTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));
    private AppDatabase database() { return new AppDatabase(folder.getRoot().toPath().resolve("audit")); }

    @Test public void initializationKeepsStoredCustomAndEmptyScopes() throws Exception {
        var db = database(); var store = new DetectWordStore(db);
        var saved = List.of(new WordDictionary.Rule("虚构错词", "虚构正词", "错别字", "一般", ""));
        store.save("", saved); store.save("empty.test", List.of());
        var custom = new WordDictionary.Rule("自定义词", "自定义建议", "自定义", "提示", "example.test");
        store.save("example.test", List.of(custom));
        store.ensureMigrated();
        assertEquals(saved, store.load(""));
        assertEquals(List.of(custom), store.load("example.test"));
        var config = new io.github.xunlian.config.TextDetectionConfig(); config.rulesCsv = "";
        store.resolve(config, "https://empty.test/");
        assertTrue(WordDictionary.parse(config.rulesCsv).isEmpty());
        store.ensureMigrated();
        assertEquals(saved, store.load(""));
        assertEquals("1", db.read("detect-words-migrated"));
        assertNull(db.read("detect-words-governance-v2"));
    }

    @Test public void existingHistoricalBackupDoesNotTriggerObsoleteUpgrade() throws Exception {
        var db = database(); var store = new DetectWordStore(db);
        var saved = List.of(new WordDictionary.Rule("虚构词条", "自定义建议", "自定义", "提示", ""));
        store.save("", saved);
        String key = "dictionary-v1-backup:" + TextDetectionEngine.hash("");
        db.write(key, "existing backup");
        store.ensureMigrated();
        assertEquals(saved, store.load(""));
        assertEquals("existing backup", db.read(key));
        assertNull(db.read("detect-words-governance-v2"));
    }

    @Test public void historicalRulesStayImmutableAfterCurrentDictionaryChanges() throws Exception {
        var db=database();var history=new ScanHistoryStore(db);var summary=new Crawler.Summary();
        summary.config=new CrawlConfig();summary.startUrl="https://example.test/";summary.finished=true;
        String csv="错词,正词,错别字,一般,\n";summary.config.textDetection.rulesCsv=csv;
        String id=history.start("快照","手动检测");history.save(id,List.of(summary),List.of(),false);
        new DetectWordStore(db).saveCsv("","另词,另正词,错别字,一般,\n");
        var restored=history.load(id).summaries().get(0).config.textDetection;
        assertEquals(WordDictionary.parse(csv),WordDictionary.parse(restored.rulesCsv));
        assertFalse(restored.dictionaryRevision.isBlank());
        try(var c=db.open();var p=c.prepareStatement("SELECT summaries FROM scan_run WHERE id=?")) {
            p.setString(1,id);try(var r=p.executeQuery()){assertTrue(r.next());assertFalse(r.getString(1).contains("错词"));}
        }
    }

    @Test public void reevaluationPersistsSeparatelyAndKeepsOriginalEvidence() throws Exception {
        var db=database();new DetectWordStore(db).saveCsv("",WordDictionary.defaults());
        var record=new LinkRecord("example.test","https://example.test/news",true);record.textScan=new TextScan();
        record.textScan.add(new TextScan.Finding("error","general","标识","标志","旧依据","政府网站标识码","HTTP / footer",35,"词库"));
        record.textScan.add(new TextScan.Finding("error","general","的的","的","旧依据","加强工作的的重视","HTTP / p",45,"词库"));
        var report=new TextReevaluationStore(db).evaluate(List.of(record));
        assertEquals(2,report.originalCount());assertEquals(1,report.retained());assertEquals(1,report.removed());
        assertEquals(2,record.textScan.findings().size());assertEquals(45,record.textScan.findings().get(1).offset());
        assertNotNull(db.read("text-reevaluation:"+report.id()));
        assertTrue(report.details().contains("不是整页重扫"));
        new ScanHistoryStore(db).clearHistory();
        assertNull(db.read("text-reevaluation:"+report.id()));
    }
}
