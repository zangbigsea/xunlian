package io.github.xunlian.schedule;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * 为每次定时执行创建独立归档目录，持续写入 UTF-8 日志并及时落盘。
 *
 * @author zanghaibin
 */
public final class ScheduledRunLog implements AutoCloseable {
    private final Path directory;
    private final BufferedWriter writer;

    public ScheduledRunLog(Path reports, ScheduledTask task) throws IOException {
        String stamp =
                LocalDateTime.now(ZoneId.of("Asia/Shanghai"))
                        .format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS"));
        directory = reports.resolve(stamp + "_" + UUID.randomUUID().toString().substring(0, 8));
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("task-id.txt"), task.id(), StandardCharsets.UTF_8);
        writer =
                Files.newBufferedWriter(directory.resolve("execution.log"), StandardCharsets.UTF_8);
        append("定时任务：" + task.name() + "；任务 ID：" + task.id());
    }

    /** 返回本次执行的报告和日志归档目录。 */
    public Path directory() {
        return directory;
    }

    /** 追加一行日志并立即刷新到磁盘。 */
    public synchronized void append(String line) throws IOException {
        writer.write(line);
        writer.newLine();
        writer.flush();
    }

    @Override
    public synchronized void close() throws IOException {
        writer.close();
    }
}
