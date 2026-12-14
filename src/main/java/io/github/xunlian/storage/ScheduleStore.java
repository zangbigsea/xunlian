package io.github.xunlian.storage;

import io.github.xunlian.schedule.ScheduledTask;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/**
 * 持久化定时任务定义与下次执行时间，不保存浏览器会话或检测结果。
 *
 * @author zanghaibin
 */
public class ScheduleStore {
    private final Path file;
    private AppDatabase database;

    public ScheduleStore(Path file) {
        this.file = file.toAbsolutePath();
    }

    public ScheduleStore(Path legacyFile, AppDatabase database) {
        this(legacyFile);
        this.database = database;
    }

    public static ScheduleStore defaultStore() {
        ScheduleStore store =
                new ScheduleStore(Path.of(System.getProperty("user.dir"), "schedules.properties"));
        store.database = AppDatabase.defaultDatabase();
        return store;
    }

    /** 从配置文件加载任务，并检查持久化字段的有效性。 */
    public List<ScheduledTask> load() throws IOException {
        if (database == null && !Files.exists(file)) return new ArrayList<>();
        Properties p =
                database == null ? new Properties() : database.loadProperties("schedules", file);
        try (Reader reader =
                database == null
                        ? Files.newBufferedReader(file, StandardCharsets.UTF_8)
                        : new java.io.StringReader("")) {
            if (database == null) p.load(reader);
            int count = Integer.parseInt(p.getProperty("count", "0"));
            if (count < 0 || count > 10000) throw new IllegalArgumentException("任务数量无效");
            List<ScheduledTask> tasks = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            for (int i = 0; i < count; i++) {
                String prefix = "task." + i + ".";
                String enabled = p.getProperty(prefix + "enabled");
                if (!"true".equals(enabled) && !"false".equals(enabled))
                    throw new IllegalArgumentException("启用状态无效");
                ScheduledTask task =
                        new ScheduledTask(
                                p.getProperty(prefix + "id"),
                                p.getProperty(prefix + "name"),
                                Arrays.asList(p.getProperty(prefix + "urls").split("\n")),
                                Instant.parse(p.getProperty(prefix + "nextRun")),
                                Long.parseLong(p.getProperty(prefix + "intervalMinutes")),
                                Boolean.parseBoolean(enabled),
                                p.getProperty(prefix + "cron", ""),
                                Boolean.parseBoolean(
                                        p.getProperty(prefix + "emailNotification", "false")));
                if (!ids.add(task.id())) throw new IllegalArgumentException("任务 ID 重复");
                tasks.add(task);
            }
            if (database != null) database.importPropertiesIfMissing("schedules", p);
            return tasks;
        } catch (RuntimeException ex) {
            throw new IOException("定时任务配置无效：" + ex.getMessage(), ex);
        }
    }

    /** 将任务列表写入临时文件，再替换原有配置。 */
    public void save(List<ScheduledTask> tasks) throws IOException {
        Properties p = new Properties();
        p.setProperty("count", String.valueOf(tasks.size()));
        for (int i = 0; i < tasks.size(); i++) {
            ScheduledTask task = tasks.get(i);
            String prefix = "task." + i + ".";
            p.setProperty(prefix + "id", task.id());
            p.setProperty(prefix + "name", task.name());
            p.setProperty(prefix + "urls", String.join("\n", task.urls()));
            p.setProperty(prefix + "nextRun", task.nextRun().toString());
            p.setProperty(prefix + "intervalMinutes", String.valueOf(task.intervalMinutes()));
            p.setProperty(prefix + "cron", task.cronExpression());
            p.setProperty(prefix + "enabled", String.valueOf(task.enabled()));
            p.setProperty(prefix + "emailNotification", String.valueOf(task.emailNotification()));
        }
        if (database != null) {
            database.saveProperties("schedules", p);
            return;
        }
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "schedules-", ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                p.store(writer, "Xunlian scheduled tasks");
            }
            try {
                Files.move(
                        temporary,
                        file,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
