package io.github.xunlian.storage;

import io.github.xunlian.config.CrawlConfig;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * 验证独立站点配置的隔离、回退、长地址及无表结构变更的持久化。
 *
 * @author zanghaibin
 */
public class SiteCrawlSettingsStoreTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));
    @Test public void roundTripIsolationFallbackAndClear() throws Exception {
        AppDatabase db = new AppDatabase(folder.getRoot().toPath().resolve("profiles"));
        SiteCrawlSettingsStore store = new SiteCrawlSettingsStore(db);
        CrawlConfig fallback = new CrawlConfig(); fallback.timeoutMs = 23000;
        assertEquals(23000, store.resolve("example.test", fallback).timeoutMs);
        CrawlConfig c = new CrawlConfig(); c.timeoutMs = 42000; c.renderWaitMs = 12000;
        c.forceRenderPaths = "^/news/"; c.ignoredQueryParameters = "utm_source";
        String url = "https://example.test/" + "long-path/".repeat(30);
        store.save(url, c);
        CrawlConfig loaded = new SiteCrawlSettingsStore(db).resolve(url, fallback);
        assertEquals(42000, loaded.timeoutMs); assertEquals(12000, loaded.renderWaitMs);
        assertEquals("^/news/", loaded.forceRenderPaths);
        assertEquals("utm_source", loaded.ignoredQueryParameters);
        assertEquals(23000, store.resolve("other.test", fallback).timeoutMs);
        store.clear(url); assertNull(store.load(url));
        assertEquals(23000, store.resolve(url, fallback).timeoutMs);
    }
    @Test public void invalidRulesDoNotOverwriteSavedProfile() throws Exception {
        SiteCrawlSettingsStore store = new SiteCrawlSettingsStore(new AppDatabase(folder.getRoot().toPath().resolve("invalid")));
        CrawlConfig c = new CrawlConfig(); store.save("example.test", c);
        c.forceRenderPaths = "[";
        assertThrows(IllegalArgumentException.class, () -> store.save("example.test", c));
        assertEquals("", store.load("example.test").forceRenderPaths);
        c.forceRenderPaths = ""; c.ignoredQueryParameters = "page=1";
        assertThrows(IllegalArgumentException.class, () -> store.save("example.test", c));
    }
}
