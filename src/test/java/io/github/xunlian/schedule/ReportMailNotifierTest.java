package io.github.xunlian.schedule;

import static org.junit.Assert.*;

import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.model.LinkRecord;
import io.github.xunlian.storage.MailSettingsStore;
import io.github.xunlian.storage.ScheduleStore;

import jakarta.mail.Message;
import jakarta.mail.Multipart;
import jakarta.mail.internet.MimeMessage;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/**
 * 离线验证邮件按负责人聚合、附件数据隔离、失败继续以及配置兼容与授权码保护。
 *
 * @author zanghaibin
 */
public class ReportMailNotifierTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));

    private MailSettingsStore.Settings settings() {
        return new MailSettingsStore.Settings(
                "smtp.example.test",
                465,
                true,
                "sender@example.test",
                "test-secret",
                "sender@example.test");
    }

    private ScheduledTask task() {
        return new ScheduledTask(
                "mail-task",
                "定时巡检",
                List.of("http://alpha.test/"),
                Instant.now(),
                0,
                true,
                "",
                true);
    }

    private Crawler.Summary site(String host, String email) {
        var summary = new Crawler.Summary();
        summary.site = host;
        summary.startUrl = "http://" + host + "/";
        summary.ownerEmail = email;
        summary.finished = true;
        summary.checked = 1;
        return summary;
    }

    private List<LinkRecord> records(List<Crawler.Summary> summaries) {
        return summaries.stream()
                .map(summary -> new LinkRecord(summary.site, summary.startUrl, true))
                .toList();
    }

    @Test
    public void oneMessagePerOwnerWithOnlyTheirOwnSites() throws Exception {
        List<Crawler.Summary> sites =
                List.of(
                        site("alpha.test", "OWNER@example.test"),
                        site("beta.test", "owner@example.test"),
                        site("private.test", "other@example.test"));
        sites.get(0).renderFailures = Map.of("http://alpha.test/", "渲染未完成");
        List<MimeMessage> messages = new ArrayList<>();
        new ReportMailNotifier((config, message) -> messages.add(message))
                .notify(
                        task(),
                        sites,
                        records(sites),
                        folder.newFolder("run").toPath(),
                        settings(),
                        line -> {});
        assertEquals(2, messages.size());
        MimeMessage first = messages.get(0);
        assertEquals(1, first.getAllRecipients().length);
        assertEquals(
                "owner@example.test", first.getRecipients(Message.RecipientType.TO)[0].toString());
        assertTrue(first.getSubject().contains("2 个网站"));
        Multipart parts = (Multipart) first.getContent();
        assertEquals(2, parts.getCount());
        assertTrue(parts.getBodyPart(0).getContent().toString().contains("部分完成"));
        String report =
                new String(
                        parts.getBodyPart(1).getInputStream().readAllBytes(),
                        StandardCharsets.UTF_8);
        assertTrue(report.contains("alpha.test"));
        assertTrue(report.contains("beta.test"));
        assertFalse(report.contains("private.test"));
        var serialized = new java.io.ByteArrayOutputStream();
        first.writeTo(serialized);
        assertTrue(serialized.size() > 1000);
    }

    @Test public void reportsSensitiveFindingsIndependentlyOfAccessWarnings() throws Exception {
        var summary = site("alpha.test", "owner@example.test");
        LinkRecord record = new LinkRecord(summary.site, summary.startUrl, true);
        record.level = LinkRecord.Level.OK; record.status = 200;
        record.contentScan = new io.github.xunlian.model.ContentScan();
        record.contentScan.inspect("13800138000", "HTTP 源码");
        List<MimeMessage> messages = new ArrayList<>();
        new ReportMailNotifier((config, message) -> messages.add(message)).notify(task(), List.of(summary),
                List.of(record), folder.newFolder("sensitive").toPath(), settings(), line -> {});
        String body = ((Multipart) messages.get(0).getContent()).getBodyPart(0).getContent().toString();
        assertTrue(body.contains("警告 0"));
        assertTrue(body.contains("敏感信息：命中 1 条，涉及 1 个地址"));
        assertFalse(body.contains("13800138000"));
    }

    @Test
    public void summarizesIssuesAndDoesNotResendSameExecution() throws Exception {
        var summary = site("alpha.test", "owner@example.test");
        summary.checked = 1252;
        summary.broken = 23;
        summary.pending = 2;
        summary.startTime = Instant.parse("2026-11-13T07:50:00Z").toEpochMilli();
        summary.durationMs = 226000;
        var issue = new LinkRecord(summary.site, "http://alpha.test/missing", true);
        issue.level = LinkRecord.Level.BROKEN;
        issue.status = 404;
        issue.sources.add("http://alpha.test/source");
        var privateIssue = new LinkRecord("private.test", "http://private.test/secret", true);
        privateIssue.level = LinkRecord.Level.BROKEN;
        var directory = folder.newFolder("dedup").toPath();
        List<MimeMessage> messages = new ArrayList<>();
        ReportMailNotifier.Sender sender = (config, message) -> messages.add(message);
        new ReportMailNotifier(sender)
                .notify(
                        task(),
                        List.of(summary),
                        List.of(issue, privateIssue),
                        directory,
                        settings(),
                        line -> {});
        new ReportMailNotifier(sender)
                .notify(
                        task(),
                        List.of(summary),
                        List.of(issue, privateIssue),
                        directory,
                        settings(),
                        line -> {});
        assertEquals(1, messages.size());
        String body =
                ((Multipart) messages.get(0).getContent()).getBodyPart(0).getContent().toString();
        assertTrue(body.contains("本次扫描总结"));
        assertTrue(body.contains("已检查 1252；失效 23"));
        assertTrue(body.contains("2026-11-13 15:50:00"));
        assertTrue(body.contains("耗时 226 秒"));
        assertTrue(body.contains("部分结果不完整"));
        assertTrue(body.contains("HTTP 404"));
        assertTrue(body.contains("http://alpha.test/source"));
        assertFalse(body.contains("private.test"));
        new ReportMailNotifier(sender)
                .notify(
                        task(),
                        List.of(summary),
                        List.of(issue),
                        folder.newFolder("next-run").toPath(),
                        settings(),
                        line -> {});
        assertEquals(2, messages.size());
    }

    @Test
    public void skipsMissingOwnersAndContinuesAfterRecipientFailure() throws Exception {
        List<Crawler.Summary> sites =
                List.of(
                        site("alpha.test", "owner@example.test"),
                        site("beta.test", "other@example.test"),
                        site("none.test", ""),
                        site("bad.test", "bad-address"));
        List<String> attempts = new ArrayList<>(), logs = new ArrayList<>();
        new ReportMailNotifier(
                        (config, message) -> {
                            attempts.add(message.getAllRecipients()[0].toString());
                            if (attempts.size() == 1)
                                throw new java.io.IOException("SMTP rejected test-secret");
                        })
                .notify(
                        task(),
                        sites,
                        records(sites),
                        folder.newFolder("failures").toPath(),
                        settings(),
                        logs::add);
        assertEquals(List.of("owner@example.test", "other@example.test"), attempts);
        assertTrue(logs.stream().anyMatch(line -> line.contains("邮件发送失败")));
        assertTrue(logs.stream().anyMatch(line -> line.contains("邮件已提交")));
        assertFalse(String.join("\n", logs).contains("test-secret"));
    }

    @Test
    public void notificationFlagSurvivesDispatchPauseAndStore() throws Exception {
        var store = new ScheduleStore(folder.getRoot().toPath().resolve("schedules.properties"));
        var task = task();
        store.save(List.of(task));
        assertTrue(store.load().get(0).emailNotification());
        assertTrue(task.withEnabled(false).emailNotification());
        assertTrue(task.afterDispatch(Instant.now()).emailNotification());
        var cron =
                new ScheduledTask(
                        "cron", "巡检", task.urls(), Instant.now(), 0, true, "0 0 9 * * ?", true);
        assertTrue(cron.afterDispatch(Instant.now()).emailNotification());
        String legacy =
                Files.readString(folder.getRoot().toPath().resolve("schedules.properties"))
                        .replace("task.0.emailNotification=true", "");
        Files.writeString(folder.getRoot().toPath().resolve("schedules.properties"), legacy);
        assertFalse(store.load().get(0).emailNotification());
    }

    @Test
    public void settingsNeverPersistPasswordOrExposeItInToString() throws Exception {
        org.junit.Assume.assumeTrue(com.sun.jna.Platform.isWindows());
        Path file = folder.getRoot().toPath().resolve("mail.properties");
        var store = new MailSettingsStore(file);
        store.save(settings());
        assertFalse(Files.readString(file).contains("test-secret"));
        assertTrue(Files.readString(file).contains("password.encrypted"));
        assertFalse(settings().toString().contains("test-secret"));
        assertEquals("test-secret", new MailSettingsStore(file).load().password());
        assertEquals("smtp.example.test", store.load().host());
    }

    @Test
    public void rejectsMultipleRecipientsAndHeaderInjection() {
        for (String invalid :
                List.of(
                        "a@example.test,b@example.test",
                        "a@example.test\r\nBcc: b@example.test",
                        "missing")) {
            try {
                MailSettingsStore.address(invalid);
                fail("应拒绝无效邮箱");
            } catch (IllegalArgumentException expected) {
            }
        }
    }
}
