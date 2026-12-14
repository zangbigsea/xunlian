package io.github.xunlian.schedule;

import static org.junit.Assert.*;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.time.Instant;
import java.util.List;

/**
 * 验证定时任务日志实时落盘、保留中文与失败原因，并为每次执行建立独立归档。
 *
 * @author zanghaibin
 */
public class ScheduledRunLogTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));

    @Test
    public void flushesBeforeCompletionAndKeepsSeparateRuns() throws Exception {
        var root = folder.newFolder("reports").toPath();
        var task = ScheduledTask.create("中文巡检", List.of("http://example.test/"), Instant.now(), 0);
        java.nio.file.Path first;
        try (var log = new ScheduledRunLog(root, task)) {
            first = log.directory();
            log.append("启动失败：Chrome 会话断开");
            assertEquals(task.id(), Files.readString(first.resolve("task-id.txt")));
            assertTrue(
                    Files.readString(first.resolve("execution.log")).contains("启动失败：Chrome 会话断开"));
        }
        try (var log = new ScheduledRunLog(root, task)) {
            assertNotEquals(first, log.directory());
            assertFalse(
                    Files.readString(log.directory().resolve("execution.log"))
                            .contains("Chrome 会话断开"));
        }
        assertTrue(Files.readString(first.resolve("execution.log")).contains("中文巡检"));
    }
}
