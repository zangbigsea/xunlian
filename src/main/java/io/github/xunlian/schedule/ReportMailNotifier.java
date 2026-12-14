package io.github.xunlian.schedule;

import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.report.ReportExporter;
import io.github.xunlian.storage.MailSettingsStore;

import jakarta.mail.*;
import jakarta.mail.internet.*;

import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/**
 * 按负责人聚合一次定时执行的结果，为每个邮箱生成独立报告并发送一封邮件。
 *
 * @author zanghaibin
 */
public final class ReportMailNotifier {
    /**
     * 隔离真实 SMTP 传输，允许离线验证收件人及附件而不发送外部邮件。
     *
     * @author zanghaibin
     */
    @FunctionalInterface
    public interface Sender {
        void send(MailSettingsStore.Settings settings, MimeMessage message) throws Exception;
    }

    private final Sender sender;

    public ReportMailNotifier() {
        this(ReportMailNotifier::sendSmtp);
    }

    public ReportMailNotifier(Sender sender) {
        this.sender = sender;
    }

    public void notify(
            ScheduledTask task,
            List<Crawler.Summary> summaries,
            List<LinkRecord> records,
            Path directory,
            MailSettingsStore.Settings settings,
            Consumer<String> log)
            throws Exception {
        synchronized (ReportMailNotifier.class) {
            Map<String, List<Crawler.Summary>> groups = new LinkedHashMap<>();
            for (var summary : summaries) {
                if (summary.ownerEmail == null || summary.ownerEmail.isBlank()) {
                    log.accept("邮件跳过：" + summary.site + " 未配置负责人邮箱");
                    continue;
                }
                try {
                    String email =
                            MailSettingsStore.address(summary.ownerEmail).toLowerCase(Locale.ROOT);
                    groups.computeIfAbsent(email, key -> new ArrayList<>()).add(summary);
                } catch (IllegalArgumentException ex) {
                    log.accept("邮件跳过：" + summary.site + " 的负责人邮箱无效");
                }
            }
            if (groups.isEmpty()) {
                log.accept("邮件提醒未发送：没有有效的负责人邮箱");
                return;
            }
            settings.validate();
            Files.createDirectories(directory.resolve("mail"));
            int index = 0;
            for (var group : groups.entrySet()) {
                index++;
                try {
                    Path sent =
                            directory
                                    .resolve("mail")
                                    .resolve(
                                            UUID.nameUUIDFromBytes(
                                                            group.getKey()
                                                                    .getBytes(
                                                                            java.nio.charset
                                                                                    .StandardCharsets
                                                                                    .UTF_8))
                                                    + ".sent");
                    if (Files.exists(sent)) {
                        log.accept("邮件跳过：本次执行已向 " + group.getKey() + " 提交过报告");
                        continue;
                    }
                    Set<String> sites = new HashSet<>();
                    group.getValue().forEach(summary -> sites.add(summary.site));
                    List<LinkRecord> inventory =
                            records.stream().filter(record -> sites.contains(record.site)).toList();
                    List<LinkRecord> issues =
                            inventory.stream()
                                    .filter(
                                            record ->
                                                    record.level == LinkRecord.Level.BROKEN
                                                            || record.level
                                                                    == LinkRecord.Level.WARN)
                                    .toList();
                    Path report =
                            directory
                                    .resolve("mail")
                                    .resolve(String.format("report-%03d.html", index));
                    ReportExporter.exportHtml(report.toFile(), issues, group.getValue(), inventory);
                    MimeMessage message =
                            message(
                                    settings,
                                    task,
                                    group.getKey(),
                                    group.getValue(),
                                    report,
                                    inventory);
                    sender.send(settings, message);
                    Files.writeString(sent, message.getMessageID());
                    log.accept(
                            "邮件已提交 SMTP："
                                    + group.getKey()
                                    + "，聚合 "
                                    + group.getValue().size()
                                    + " 个网站，1 份报告");
                } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("ReportMailNotifier 操作异常", ex, settings.password());
                    String reason = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                    if (!settings.password().isEmpty())
                        reason = reason.replace(settings.password(), "***");
                    log.accept("邮件发送失败：" + group.getKey() + "；" + reason);
                }
            }
        }
    }

    public static MimeMessage message(
            MailSettingsStore.Settings settings,
            ScheduledTask task,
            String recipient,
            List<Crawler.Summary> summaries,
            Path report)
            throws Exception {
        return message(settings, task, recipient, summaries, report, List.of());
    }

    public static MimeMessage message(
            MailSettingsStore.Settings settings,
            ScheduledTask task,
            String recipient,
            List<Crawler.Summary> summaries,
            Path report,
            List<LinkRecord> records)
            throws Exception {
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setFrom(new InternetAddress(MailSettingsStore.address(settings.from())));
        message.setRecipient(
                Message.RecipientType.TO,
                new InternetAddress(MailSettingsStore.address(recipient)));
        message.setSubject("巡链 · 网站检测报告 · " + task.name() + "（" + summaries.size() + " 个网站）", "UTF-8");
        message.setSentDate(new Date());
        StringBuilder text =
                new StringBuilder("定时任务：")
                        .append(task.name())
                        .append("\n执行标识：")
                        .append(report.toAbsolutePath().getParent().getParent().getFileName())
                        .append("\n");
        var format =
                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                        .withZone(java.time.ZoneId.of("Asia/Shanghai"));
        long start =
                summaries.stream().mapToLong(s -> s.startTime).filter(t -> t > 0).min().orElse(0);
        long end =
                summaries.stream()
                        .filter(s -> s.startTime > 0)
                        .mapToLong(s -> s.startTime + s.durationMs)
                        .max()
                        .orElse(0);
        if (start > 0)
            text.append("扫描时间（北京时间）：")
                    .append(format.format(java.time.Instant.ofEpochMilli(start)))
                    .append(" 至 ")
                    .append(format.format(java.time.Instant.ofEpochMilli(end)))
                    .append("；耗时 ")
                    .append((end - start) / 1000)
                    .append(" 秒\n");
        int checked = summaries.stream().mapToInt(s -> s.checked).sum();
        int broken = summaries.stream().mapToInt(s -> s.broken).sum();
        int warn = summaries.stream().mapToInt(s -> s.warn).sum();
        boolean incomplete =
                summaries.stream()
                        .anyMatch(
                                s ->
                                        s.stopped
                                                || !s.finished
                                                || s.pending > 0
                                                || !s.renderFailures.isEmpty());
        text.append("\n【本次扫描总结】\n")
                .append("扫描 ")
                .append(summaries.size())
                .append(" 个网站；")
                .append(incomplete ? "部分结果不完整，请结合待检查及动态扫描失败情况复核。" : "本次扫描已完成（受检测范围及配置限制）。")
                .append("\n已检查 ")
                .append(checked)
                .append("；失效 ")
                .append(broken)
                .append("；警告 ")
                .append(warn)
                .append("；待检查 ")
                .append(summaries.stream().mapToInt(s -> s.pending).sum())
                .append("；已排除 ")
                .append(summaries.stream().mapToInt(s -> s.excluded).sum())
                .append("\n")
                .append(broken > 0 ? "建议优先核实失效链接及其引用页面，修复错误地址或移除无效引用。" : "本次扫描范围内未发现失效链接。")
                .append(warn > 0 ? "警告项需人工确认，不直接认定为失效。" : "")
                .append("\n敏感信息：命中 ")
                .append(records.stream().mapToInt(r -> r.contentScan == null ? 0 : r.contentScan.findingCount()).sum())
                .append(" 条，涉及 ")
                .append(records.stream().filter(r -> r.contentScan != null && r.contentScan.hasFindings()).count())
                .append(" 个地址；与链接访问状态独立统计，脱敏证据见附件“敏感信息”页签。")
                .append("\n错敏词：疑似问题 ")
                .append(records.stream().mapToInt(r -> r.textScan == null ? 0 : r.textScan.findings().size()).sum())
                .append(" 条；校对证据和检测覆盖见附件“错敏词”页签，未完成检测不代表无问题。")
                .append("\n\n【各网站检测情况】\n");
        for (var summary : summaries) {
            text.append(summary.startUrl)
                    .append("\n状态：")
                    .append(
                            summary.stopped
                                    ? "已停止（结果不完整）"
                                    : !summary.finished
                                            ? "尚未完成"
                                            : summary.pending > 0
                                                            || !summary.renderFailures.isEmpty()
                                                    ? "部分完成（存在待检查或动态扫描未完成）"
                                                    : "已完成")
                    .append("；发现 ")
                    .append(summary.discovered)
                    .append("；已检查 ")
                    .append(summary.checked)
                    .append("；失效 ")
                    .append(summary.broken)
                    .append("；警告 ")
                    .append(summary.warn)
                    .append("；待检查 ")
                    .append(summary.pending)
                    .append("；已排除 ")
                    .append(summary.excluded)
                    .append("\n解析页面 ")
                    .append(summary.pagesParsed)
                    .append("；动态扫描失败 ")
                    .append(summary.renderFailures.size())
                    .append("\n\n");
        }
        var issues =
                records.stream()
                        .filter(
                                r ->
                                        r.level == LinkRecord.Level.BROKEN
                                                || r.level == LinkRecord.Level.WARN)
                        .sorted(
                                Comparator.comparingInt(
                                                (LinkRecord r) ->
                                                        r.level == LinkRecord.Level.BROKEN ? 0 : 1)
                                        .thenComparing(r -> r.url))
                        .toList();
        if (!issues.isEmpty()) {
            text.append("【主要问题（前 10 条，失效优先）】\n");
            for (var issue : issues.stream().limit(10).toList()) {
                text.append(issue.level.label)
                        .append(" | ")
                        .append(issue.status > 0 ? "HTTP " + issue.status : "无响应/网络错误")
                        .append(" | ")
                        .append(issue.url)
                        .append("\n");
                if (issue.error != null && !issue.error.isBlank())
                    text.append("原因：").append(issue.error).append("\n");
                issue.sources.stream()
                        .sorted()
                        .findFirst()
                        .ifPresent(source -> text.append("引用来源：").append(source).append("\n"));
            }
        }
        text.append("\n详细链接、全部引用来源及浏览器复核证据请查看附件 xunlian-report.html。\n")
                .append("统计按各站点检测记录汇总，已排除项不计入已检查；同一链接跨站点可能重复计数。\n");
        MimeBodyPart body = new MimeBodyPart();
        body.setText(text.toString(), "UTF-8");
        MimeBodyPart attachment = new MimeBodyPart();
        attachment.attachFile(report.toFile(), "text/html", "base64");
        attachment.setFileName("xunlian-report.html");
        MimeMultipart parts = new MimeMultipart();
        parts.addBodyPart(body);
        parts.addBodyPart(attachment);
        message.setContent(parts);
        message.saveChanges();
        return message;
    }

    private static void sendSmtp(MailSettingsStore.Settings settings, MimeMessage message)
            throws Exception {
        Properties p = new Properties();
        p.setProperty("mail.smtp.auth", String.valueOf(!settings.username().isBlank()));
        p.setProperty("mail.smtp.ssl.enable", String.valueOf(settings.ssl()));
        p.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        p.setProperty("mail.smtp.starttls.enable", String.valueOf(!settings.ssl()));
        p.setProperty("mail.smtp.starttls.required", String.valueOf(!settings.ssl()));
        p.setProperty("mail.smtp.connectiontimeout", "10000");
        p.setProperty("mail.smtp.timeout", "20000");
        p.setProperty("mail.smtp.writetimeout", "20000");
        try (Transport transport = Session.getInstance(p).getTransport("smtp")) {
            transport.connect(
                    settings.host(),
                    settings.port(),
                    settings.username().isBlank() ? null : settings.username(),
                    settings.username().isBlank() ? null : settings.password());
            transport.sendMessage(message, message.getAllRecipients());
        }
    }
}
