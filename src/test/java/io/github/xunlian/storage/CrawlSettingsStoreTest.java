package io.github.xunlian.storage;

import static org.junit.Assert.*;

import io.github.xunlian.config.CrawlConfig;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 验证默认检测设置的持久化、中文规则、恢复初始和损坏配置处理。
 *
 * @author zanghaibin
 */
public class CrawlSettingsStoreTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));

    @Test
    public void roundTripsAllEditableSettingsWithoutTaskData() throws Exception {
        Path file = folder.getRoot().toPath().resolve("settings.properties");
        CrawlSettingsStore store = new CrawlSettingsStore(file);
        CrawlConfig c = new CrawlConfig();
        c.threads = 12;
        c.maxDepth = 7;
        c.maxPages = 1234;
        c.timeoutMs = 24000;
        c.delayMs = 1200;
        c.browserCount = 3;
        c.maxPaginationClicks = 30;
        c.renderMode = CrawlConfig.RenderMode.OFF;
        c.showBrowser = true;
        c.checkExternal = false;
        c.checkResources = true;
        c.includeSubdomains = true;
        c.insecure = true;
        c.excludes = "# 中文注释\nregex:.*\\.png$\n跳过此路径";
        c.startUrl = "https://private.example/";
        c.ownerEmail = "private@example.test";
        store.save(c);
        CrawlConfig loaded = new CrawlSettingsStore(file).load();
        for (String field :
                new String[] {
                    "threads",
                    "maxDepth",
                    "maxPages",
                    "timeoutMs",
                    "delayMs",
                    "browserCount",
                    "maxPaginationClicks",
                    "renderMode",
                    "showBrowser",
                    "checkExternal",
                    "checkResources",
                    "includeSubdomains",
                    "insecure",
                    "excludes"
                }) {
            assertEquals(
                    field,
                    CrawlConfig.class.getField(field).get(c),
                    CrawlConfig.class.getField(field).get(loaded));
        }
        assertNull(loaded.startUrl);
        assertEquals("", loaded.ownerEmail);
        assertFalse(Files.readString(file).contains("private.example"));
    }

    @Test
    public void missingFileUsesInitialSettingsAndResetPersists() throws Exception {
        Path file = folder.getRoot().toPath().resolve("settings.properties");
        CrawlSettingsStore store = new CrawlSettingsStore(file);
        assertEquals(4, store.load().threads);
        CrawlConfig c = new CrawlConfig();
        c.threads = 10;
        store.save(c);
        store.save(new CrawlConfig());
        assertEquals(4, store.load().threads);
        assertEquals(CrawlConfig.DEFAULT_EXCLUDES, store.load().excludes);
    }

    @Test
    public void invalidSaveDoesNotOverwriteExistingSettings() throws Exception {
        Path file = folder.getRoot().toPath().resolve("settings.properties");
        CrawlSettingsStore store = new CrawlSettingsStore(file);
        store.save(new CrawlConfig());
        String saved = Files.readString(file);
        CrawlConfig invalid = new CrawlConfig();
        invalid.threads = 0;
        assertThrows(IllegalArgumentException.class, () -> store.save(invalid));
        invalid.threads = 4;
        invalid.excludes = "regex:[";
        assertThrows(IllegalArgumentException.class, () -> store.save(invalid));
        assertEquals(saved, Files.readString(file));
    }

    @Test
    public void rejectsCorruptNumbersBooleanAndRenderMode() throws Exception {
        Path file = folder.getRoot().toPath().resolve("settings.properties");
        CrawlSettingsStore store = new CrawlSettingsStore(file);
        for (String bad :
                new String[] {
                    "threads=999",
                    "timeoutMs=abc",
                    "checkExternal=typo",
                    "renderMode=TYPO",
                    "excludes=regex:["
                }) {
            Files.writeString(file, bad);
            assertThrows(IOException.class, store::load);
            assertEquals(bad, Files.readString(file));
        }
    }

    @Test
    public void preservesEmptyExclusions() throws Exception {
        Path file = folder.getRoot().toPath().resolve("settings.properties");
        CrawlSettingsStore store = new CrawlSettingsStore(file);
        CrawlConfig c = new CrawlConfig();
        c.excludes = "";
        store.save(c);
        assertEquals("", store.load().excludes);
    }
}
