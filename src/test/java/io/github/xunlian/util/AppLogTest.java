package io.github.xunlian.util;

import static org.junit.Assert.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.logging.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

/**
 * 验证运行日志的 UTF-8 追加、大小轮转、北京时间、异常堆栈与敏感信息脱敏。
 *
 * @author zanghaibin
 */
public class AppLogTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));

    @Test public void writesUtf8AndAppendsAfterReopening() throws Exception {
        Path logs = folder.getRoot().toPath().resolve("logs");
        FileHandler handler = AppLog.createHandler(logs, 10000, 2);
        try {
            handler.publish(new LogRecord(Level.INFO, "中文启动"));
        } finally { handler.close(); }
        handler = AppLog.createHandler(logs, 10000, 2);
        try {
            handler.publish(new LogRecord(Level.WARNING, "检测失败"));
        } finally { handler.close(); }
        String content = Files.readString(logs.resolve("xunlian-0.log"));
        assertTrue(content.contains("中文启动"));
        assertTrue(content.contains("[WARNING]"));
        assertTrue(content.contains("检测失败"));
    }

    @Test public void rotatesWithBoundedFileCount() throws Exception {
        Path logs = folder.getRoot().toPath().resolve("logs");
        FileHandler handler = AppLog.createHandler(logs, 256, 3);
        try {
            for (int i = 0; i < 20; i++)
                handler.publish(new LogRecord(Level.INFO, "轮转" + i + "x".repeat(100)));
        } finally { handler.close(); }
        try (var files = Files.list(logs)) { assertEquals(3, files.count()); }
        assertTrue(Files.exists(logs.resolve("xunlian-2.log")));
    }

    @Test public void formatsBeijingTimeAndSanitizesNestedStack() {
        LogRecord record = new LogRecord(Level.WARNING,
                "访问 https://user:credential@example.test/page?token=urlSecret#fragment");
        record.setInstant(Instant.parse("2026-01-01T00:00:00Z"));
        record.setThrown(new IllegalStateException("外层", new RuntimeException("password=innerSecret")));
        String text = AppLog.formatRecord(record);
        assertTrue(text.contains("2026-01-01 08:00:00.000 +08:00"));
        assertTrue(text.contains("Caused by:"));
        assertTrue(text.contains("AppLogTest"));
        assertFalse(text.contains("innerSecret"));
        assertFalse(text.contains("credential"));
        assertFalse(text.contains("urlSecret"));
        assertFalse(text.contains("fragment"));
    }

    @Test public void removesSensitiveHeadersAndFields() {
        String text = AppLog.sanitize("Cookie: session=cookieSecret\nAuthorization: Bearer bearerSecret\napi_key=keySecret");
        assertFalse(text.contains("cookieSecret"));
        assertFalse(text.contains("bearerSecret"));
        assertFalse(text.contains("keySecret"));
    }
}
