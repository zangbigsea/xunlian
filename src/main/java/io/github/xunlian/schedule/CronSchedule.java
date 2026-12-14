package io.github.xunlian.schedule;

import org.quartz.CronExpression;

import java.time.Instant;
import java.util.Date;
import java.util.TimeZone;

/**
 * 以北京时间计算 Quartz 六字段 Cron 的下次执行时间。
 *
 * @author zanghaibin
 */
public final class CronSchedule {
    private CronSchedule() {}

    /** 按北京时间计算给定时刻之后的下一次 Cron 执行时间。 */
    public static Instant next(String expression, Instant after) {
        try {
            if (expression == null || expression.trim().split("\\s+").length != 6) {
                throw new IllegalArgumentException("Cron 必须包含六个字段");
            }
            CronExpression cron = new CronExpression(expression);
            cron.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
            Date next = cron.getNextValidTimeAfter(Date.from(after));
            if (next == null) throw new IllegalArgumentException("Cron 没有后续执行时间");
            return next.toInstant();
        } catch (java.text.ParseException ex) {
            throw new IllegalArgumentException("Cron 表达式无效", ex);
        }
    }
}
