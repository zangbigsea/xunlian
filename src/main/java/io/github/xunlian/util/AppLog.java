package io.github.xunlian.util;

import java.io.*;
import java.nio.file.*;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.logging.*;

/**
 * 管理 UTF-8 轮转运行日志，记录事件与异常堆栈并脱敏常见敏感信息。
 *
 * @author zanghaibin
 */
public final class AppLog {
    private static final Logger LOG = Logger.getLogger("io.github.xunlian");
    private static FileHandler handler;
    private static final DateTimeFormatter TIME = DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm:ss.SSS XXX").withZone(ZoneId.of("Asia/Shanghai"));
    private AppLog() {}

    public static synchronized void initialize() {
        if (handler != null) return;
        try {
            handler = createHandler(Path.of(System.getProperty("user.dir"), "logs"), 5 * 1024 * 1024, 5);
            LOG.addHandler(handler);
            LOG.setLevel(Level.INFO);
            LOG.setUseParentHandlers(false);
            Thread.setDefaultUncaughtExceptionHandler((thread, error) ->
                    error("未捕获异常，线程=" + thread.getName(), error));
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                info("巡链退出");
                handler.close();
            }, "xunlian-log-shutdown"));
            info("巡链启动；Java=" + System.getProperty("java.version")
                    + "；系统=" + System.getProperty("os.name")
                    + "；版本=" + System.getProperty("os.version")
                    + "；工作目录=" + System.getProperty("user.dir"));
        } catch (IOException | SecurityException ex) {
            System.err.println("无法初始化 logs 目录中的运行日志：" + sanitize(ex.toString()));
        }
    }

    static FileHandler createHandler(Path directory, int limit, int count) throws IOException {
        Files.createDirectories(directory);
        FileHandler file = new FileHandler(directory.resolve("xunlian-%g.log").toString(), limit, count, true);
        file.setEncoding("UTF-8");
        file.setFormatter(new Formatter() {
            @Override public String format(LogRecord record) { return formatRecord(record); }
        });
        return file;
    }

    static String formatRecord(LogRecord record) {
        StringBuilder text = new StringBuilder(TIME.format(record.getInstant()))
                .append(" [").append(record.getLevel()).append("] [thread-")
                .append(record.getLongThreadID()).append("] ")
                .append(record.getMessage()).append(System.lineSeparator());
        if (record.getThrown() != null) {
            StringWriter stack = new StringWriter();
            record.getThrown().printStackTrace(new PrintWriter(stack));
            text.append(stack);
        }
        return sanitize(text.toString());
    }

    static String sanitize(String text) {
        text = text.replaceAll("(?i)(https?://)[^\\s/@]+@", "$1***@");
        text = text.replaceAll("(?i)(https?://[^\\s?#]+)[?#][^\\s]*", "$1?[REDACTED]");
        text = text.replaceAll("(?im)(authorization|cookie|set-cookie)\\s*[:=][^\\r\\n]*", "$1: [REDACTED]");
        text = text.replaceAll("(?i)((?:password|passwd|token|secret|api[_-]?key)\\s*[:=]\\s*)[^\\s,;]+", "$1[REDACTED]");
        for (String name : new String[] {"XUNLIAN_SMTP_PASSWORD", "LINKCHECKER_SMTP_PASSWORD"}) {
            String secret = System.getenv(name);
            if (secret != null && !secret.isEmpty()) text = text.replace(secret, "[REDACTED]");
        }
        return io.github.xunlian.model.ContentScan.redact(text);
    }

    /** 显式提供本次操作的凭据，对异常消息及嵌套堆栈一起脱敏。 */
    public static void error(String context, Throwable error, String secret) {
        StringWriter stack = new StringWriter();
        error.printStackTrace(new PrintWriter(stack));
        String text = context + System.lineSeparator() + stack;
        if (secret != null && !secret.isEmpty()) text = text.replace(secret, "[REDACTED]");
        LOG.warning(sanitize(text));
    }

    public static void info(String message) { LOG.info(message); }
    public static void error(String context, Throwable error) { LOG.log(Level.WARNING, context, error); }
}
