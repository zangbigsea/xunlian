package io.github.xunlian.schedule;

import static org.junit.Assert.*;

import io.github.xunlian.storage.ScheduleStore;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.List;

/**
 * 验证定时任务的到期领取、忙时等待、频次推进与持久化故障处理。
 *
 * @author zanghaibin
 */
public class ScheduleServiceTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));
    private final Instant now = Instant.parse("2026-11-13T03:00:00Z");

    private ScheduleStore store() {
        return new ScheduleStore(folder.getRoot().toPath().resolve("schedules.properties"));
    }

    private ScheduledTask task(String name, Instant time, long interval) {
        return ScheduledTask.create(name, List.of("https://example.test/"), time, interval);
    }

    @Test
    public void onlyClaimsWhenDueAndIdle() throws Exception {
        ScheduleService service = new ScheduleService(store());
        ScheduledTask task = task("单次", now.plusSeconds(60), 0);
        service.put(task);
        assertTrue(service.claimDue(now, false).isEmpty());
        assertTrue(service.claimDue(now.plusSeconds(60), true).isEmpty());
        assertEquals(task, service.tasks().get(0));
        assertEquals(task, service.claimDue(now.plusSeconds(60), false).orElseThrow());
        assertTrue(service.claimDue(now.plusSeconds(61), false).isEmpty());
        assertFalse(new ScheduleService(store()).tasks().get(0).enabled());
    }

    @Test
    public void coalescesMissedOccurrencesAndKeepsCadence() throws Exception {
        ScheduleService service = new ScheduleService(store());
        ScheduledTask task = task("每小时", now.minusSeconds(3 * 3600 + 600), 60);
        service.put(task);
        assertTrue(service.claimDue(now, false).isPresent());
        ScheduledTask next = new ScheduleService(store()).tasks().get(0);
        assertEquals(now.plusSeconds(3000), next.nextRun());
        assertTrue(next.enabled());
        assertTrue(service.claimDue(now, false).isEmpty());
    }

    @Test
    public void claimsOldestTaskFirstAndRetainsOthers() throws Exception {
        ScheduleService service = new ScheduleService(store());
        ScheduledTask first = task("最早", now.minusSeconds(120), 0);
        ScheduledTask second = task("其次", now.minusSeconds(60), 0);
        service.put(second);
        service.put(first);
        assertEquals(first.id(), service.claimDue(now, false).orElseThrow().id());
        assertTrue(service.claimDue(now, true).isEmpty());
        assertEquals(second.id(), service.claimDue(now, false).orElseThrow().id());
    }

    @Test
    public void supportsPauseEditDeleteAndUnicodeRoundTrip() throws Exception {
        ScheduleService service = new ScheduleService(store());
        ScheduledTask task = task("政府网站巡检", now, 1440);
        service.put(task.withEnabled(false));
        assertTrue(service.claimDue(now, false).isEmpty());
        service.put(
                new ScheduledTask(task.id(), "已编辑", task.urls(), now.plusSeconds(10), 10080, true));
        ScheduleService loaded = new ScheduleService(store());
        assertEquals(1, loaded.tasks().size());
        assertEquals("已编辑", loaded.tasks().get(0).name());
        assertEquals(10080, loaded.tasks().get(0).intervalMinutes());
        loaded.delete(task.id());
        assertTrue(new ScheduleService(store()).tasks().isEmpty());
    }

    @Test
    public void persistenceFailureDoesNotConsumeDueTask() throws Exception {
        ScheduledTask due = task("测试", now, 0);
        ScheduleStore failing =
                new ScheduleStore(folder.getRoot().toPath().resolve("unused")) {
                    @Override
                    public List<ScheduledTask> load() {
                        return List.of(due);
                    }

                    @Override
                    public void save(List<ScheduledTask> tasks) throws IOException {
                        throw new IOException("模拟写入失败");
                    }
                };
        ScheduleService service = new ScheduleService(failing);
        assertThrows(IOException.class, () -> service.claimDue(now, false));
        assertTrue(service.tasks().get(0).enabled());
        assertEquals(now, service.tasks().get(0).nextRun());
    }

    @Test
    public void invalidTasksAndCorruptFileAreRejected() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> task("", now, 1));
        assertThrows(IllegalArgumentException.class, () -> task("错误频次", now, -1));
        assertThrows(
                IllegalArgumentException.class,
                () -> ScheduledTask.create("网址错误", List.of("javascript:bad"), now, 1));
        Path file = folder.getRoot().toPath().resolve("schedules.properties");
        Files.writeString(file, "count=1\ntask.0.enabled=typo");
        assertThrows(IOException.class, () -> new ScheduleService(store()));
    }

    @Test
    public void exactBoundaryAdvancesToNextOccurrence() {
        ScheduledTask task = task("每周", now, 10080);
        assertEquals(now.plusSeconds(10080L * 60), task.afterDispatch(now).nextRun());
    }
}
