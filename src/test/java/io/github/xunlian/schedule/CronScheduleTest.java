package io.github.xunlian.schedule;

import static org.junit.Assert.*;

import io.github.xunlian.storage.ScheduleStore;
import io.github.xunlian.ui.CronEditorPanel;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.time.Instant;
import java.util.List;

import javax.swing.SwingUtilities;

/**
 * 验证简易 Cron 的北京时间计算、月份边界、持久化和表单回填。
 *
 * @author zanghaibin
 */
public class CronScheduleTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));
    private final Instant now = Instant.parse("2026-11-13T03:07:00Z");

    @Test
    public void computesMinuteHourlyDailyAndWeeklyRulesInShanghai() {
        assertEquals(
                Instant.parse("2026-11-13T03:15:00Z"), CronSchedule.next("0 */15 * * * ?", now));
        assertEquals(Instant.parse("2026-11-13T04:05:00Z"), CronSchedule.next("0 5 * * * ?", now));
        assertEquals(Instant.parse("2026-11-14T01:00:00Z"), CronSchedule.next("0 0 9 * * ?", now));
        assertEquals(Instant.parse("2026-11-16T01:00:00Z"), CronSchedule.next("0 0 9 ? * 2", now));
        assertEquals(Instant.parse("2026-11-15T01:00:00Z"), CronSchedule.next("0 0 9 ? * 1", now));
    }

    @Test
    public void skipsMonthsWithoutSelectedDayAndHandlesLeapYear() {
        assertEquals(Instant.parse("2026-12-31T01:00:00Z"), CronSchedule.next("0 0 9 31 * ?", now));
        assertEquals(
                Instant.parse("2028-02-29T01:00:00Z"),
                CronSchedule.next("0 0 9 29 * ?", Instant.parse("2028-02-01T00:00:00Z")));
        assertEquals(
                Instant.parse("2027-03-29T01:00:00Z"),
                CronSchedule.next("0 0 9 29 * ?", Instant.parse("2027-02-01T00:00:00Z")));
    }

    @Test
    public void persistsCronAndCoalescesMissedRuns() throws Exception {
        ScheduleStore store =
                new ScheduleStore(folder.getRoot().toPath().resolve("schedules.properties"));
        ScheduleService service = new ScheduleService(store);
        ScheduledTask task =
                new ScheduledTask(
                        "cron-test",
                        "每天巡检",
                        List.of("https://example.test/"),
                        now.minusSeconds(3 * 86400),
                        0,
                        true,
                        "0 0 9 * * ?");
        service.put(task);
        assertEquals(task, new ScheduleService(store).tasks().get(0));
        assertTrue(service.claimDue(now, false).isPresent());
        assertTrue(service.claimDue(now, false).isEmpty());
        ScheduledTask next = new ScheduleService(store).tasks().get(0);
        assertEquals(Instant.parse("2026-11-14T01:00:00Z"), next.nextRun());
        assertEquals("0 0 9 * * ?", next.cronExpression());
        assertEquals(next.cronExpression(), next.withEnabled(false).cronExpression());
    }

    @Test
    public void rejectsInvalidOrWrongFieldCount() {
        for (String cron :
                new String[] {"invalid", "0 9 * * *", "0 0 25 * * ?", "0 0 9 * * ? 2027"}) {
            assertThrows(IllegalArgumentException.class, () -> CronSchedule.next(cron, now));
        }
    }

    @Test
    public void simpleFormRoundTripsEverySupportedMode() throws Exception {
        SwingUtilities.invokeAndWait(
                () -> {
                    for (String cron :
                            new String[] {
                                "",
                                "0 */15 * * * ?",
                                "0 5 * * * ?",
                                "0 0 9 * * ?",
                                "0 30 8 ? * 2",
                                "0 30 8 ? * 1",
                                "0 0 9 31 * ?"
                            }) {
                        ScheduledTask task =
                                new ScheduledTask(
                                        "form-test",
                                        "表单回填",
                                        List.of("https://example.test/"),
                                        now,
                                        0,
                                        true,
                                        cron);
                        assertEquals(cron, new CronEditorPanel(task).expression());
                    }
                });
    }
}
