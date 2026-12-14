package io.github.xunlian.ui;

import static org.junit.Assert.*;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 验证定时报告按任务标识关联，选择最新可用报告并忽略其他任务和不完整归档。
 *
 * @author zanghaibin
 */
public class ScheduleReportTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));

    @Test
    public void selectsLatestReportForTaskAcrossReloads() throws Exception {
        Path root = folder.newFolder("reports").toPath();
        archive(root, "20261113_100000", "task-a", true);
        Path latest = archive(root, "20261113_110000", "task-a", true);
        archive(root, "20261113_120000", "task-b", true);
        archive(root, "20261113_130000", "task-a", false);
        assertEquals(latest.toAbsolutePath(), SchedulePanel.latestReport(root, "task-a"));
        assertEquals(latest.toAbsolutePath(), SchedulePanel.latestReport(root, "task-a"));
        assertNull(SchedulePanel.latestReport(root, "unknown"));
    }

    @Test
    public void missingDirectoryHasNoReport() throws Exception {
        assertNull(
                SchedulePanel.latestReport(folder.getRoot().toPath().resolve("absent"), "task-a"));
    }

    @Test
    public void runningTaskLogCanExistWithoutFinishedReport() throws Exception {
        Path root = folder.newFolder("logs").toPath();
        Path previous = archive(root, "20261113_100000", "task-a", true);
        Path current = archive(root, "20261113_110000", "task-a", false).getParent();
        Files.writeString(current.resolve("execution.log"), "正在执行");
        assertEquals(
                current.resolve("execution.log").toAbsolutePath(),
                SchedulePanel.latestFile(root, "task-a", "execution.log"));
        assertEquals(previous.toAbsolutePath(), SchedulePanel.latestReport(root, "task-a"));
        assertNull(SchedulePanel.latestFile(root, "task-b", "execution.log"));
    }

    private Path archive(Path root, String name, String task, boolean complete) throws Exception {
        Path directory = Files.createDirectory(root.resolve(name));
        Files.writeString(directory.resolve("task-id.txt"), task);
        Path report = directory.resolve("report.html");
        if (complete) Files.writeString(report, "<html>report</html>");
        return report;
    }
}
