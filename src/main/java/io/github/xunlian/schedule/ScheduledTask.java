package io.github.xunlian.schedule;

import io.github.xunlian.util.UrlUtil;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 定义待检测网址、下次执行时间与固定执行规则，兼容旧版固定间隔任务。
 *
 * @author zanghaibin
 */
public record ScheduledTask(
        String id,
        String name,
        List<String> urls,
        Instant nextRun,
        long intervalMinutes,
        boolean enabled,
        String cronExpression,
        boolean emailNotification) {
    public ScheduledTask {
        urls = List.copyOf(urls);
        cronExpression = cronExpression == null ? "" : cronExpression.trim();
        if (!cronExpression.isEmpty()) {
            if (intervalMinutes != 0) throw new IllegalArgumentException("不能同时指定 Cron 与固定间隔");
        }
        if (id == null
                || id.isBlank()
                || name == null
                || name.isBlank()
                || nextRun == null
                || urls.isEmpty()
                || intervalMinutes < 0
                || intervalMinutes > 525600) {
            throw new IllegalArgumentException("任务名称、网站、执行时间或执行频次无效");
        }
        if (!cronExpression.isEmpty()) CronSchedule.next(cronExpression, nextRun);
        for (String url : urls)
            if (UrlUtil.normalizeInput(url) == null)
                throw new IllegalArgumentException("网址无效：" + url);
    }

    public ScheduledTask(
            String id,
            String name,
            List<String> urls,
            Instant nextRun,
            long intervalMinutes,
            boolean enabled,
            String cronExpression) {
        this(id, name, urls, nextRun, intervalMinutes, enabled, cronExpression, false);
    }

    public ScheduledTask(
            String id,
            String name,
            List<String> urls,
            Instant nextRun,
            long intervalMinutes,
            boolean enabled) {
        this(id, name, urls, nextRun, intervalMinutes, enabled, "");
    }

    /** 创建带新标识且默认启用的固定间隔任务。 */
    public static ScheduledTask create(
            String name, List<String> urls, Instant time, long interval) {
        return new ScheduledTask(
                UUID.randomUUID().toString(), name.trim(), urls, time, interval, true);
    }

    /** 复制当前任务，并替换启用状态。 */
    public ScheduledTask withEnabled(boolean value) {
        return new ScheduledTask(
                id, name, urls, nextRun, intervalMinutes, value, cronExpression, emailNotification);
    }

    /** 运行较慢或离线错过多次时合并为一次，下一次保持原始时间节奏。 */
    public ScheduledTask afterDispatch(Instant now) {
        if (!cronExpression.isEmpty()) {
            return new ScheduledTask(
                    id,
                    name,
                    urls,
                    CronSchedule.next(cronExpression, now),
                    0,
                    true,
                    cronExpression,
                    emailNotification);
        }
        if (intervalMinutes == 0) return withEnabled(false);
        long seconds = Math.multiplyExact(intervalMinutes, 60);
        long steps =
                Math.max(0, java.time.Duration.between(nextRun, now).getSeconds()) / seconds + 1;
        return new ScheduledTask(
                id,
                name,
                urls,
                nextRun.plusSeconds(Math.multiplyExact(steps, seconds)),
                intervalMinutes,
                true,
                cronExpression,
                emailNotification);
    }
}
