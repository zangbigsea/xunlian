package io.github.xunlian.text;

import io.github.xunlian.config.TextDetectionConfig;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * 验证跨站校对共用并发上限、暂停隔离、停止隔离及磁盘快照往返。
 *
 * @author zanghaibin
 */
public class TextWorkQueueTest {
    private TextDetectionEngine.PreparedText snapshot() {
        var config = new TextDetectionConfig(); config.dictionaryEnabled = true;
        return new TextDetectionEngine(config).prepare("<p>普通测试正文</p>", "https://example.test/", "HTTP", false);
    }

    @Test public void concurrencyIsSharedAndStoppingOneSiteDoesNotInterruptAnother() throws Exception {
        var first = new TextWorkQueue(); var second = new TextWorkQueue(); var third = new TextWorkQueue();
        var entered = new CountDownLatch(2); var release = new CountDownLatch(1);
        var stopped = new CountDownLatch(1); var thirdDone = new CountDownLatch(1);
        var active = new AtomicInteger(); var maximum = new AtomicInteger(); var otherInterrupted = new AtomicInteger();
        java.util.function.BiConsumer<TextDetectionEngine.PreparedText, Exception> block = (text, failure) -> {
            maximum.accumulateAndGet(active.incrementAndGet(), Math::max); entered.countDown();
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException ex) { otherInterrupted.incrementAndGet(); Thread.currentThread().interrupt(); }
            finally { active.decrementAndGet(); }
        };
        try {
            first.submit(snapshot(), (text, failure) -> {
                maximum.accumulateAndGet(active.incrementAndGet(), Math::max); entered.countDown();
                try { release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException ex) { stopped.countDown(); Thread.currentThread().interrupt(); }
                finally { active.decrementAndGet(); }
            });
            second.submit(snapshot(), block); assertTrue(entered.await(3, TimeUnit.SECONDS));
            third.submit(snapshot(), (text, failure) -> {
                maximum.accumulateAndGet(active.incrementAndGet(), Math::max);
                active.decrementAndGet(); thirdDone.countDown();
            });
            assertFalse(thirdDone.await(150, TimeUnit.MILLISECONDS));
            first.shutdownNow(); assertTrue(stopped.await(3, TimeUnit.SECONDS));
            assertTrue(thirdDone.await(3, TimeUnit.SECONDS)); assertEquals(0, otherInterrupted.get());
            assertEquals(2, maximum.get());
        } finally {
            release.countDown(); first.shutdownNow(); second.shutdownNow(); third.shutdownNow();
            assertTrue(first.awaitTermination(5, TimeUnit.SECONDS));
            assertTrue(second.awaitTermination(5, TimeUnit.SECONDS));
            assertTrue(third.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test public void pausedQueueDoesNotOccupyWorkersAndSnapshotRetainsText() throws Exception {
        var paused = new TextWorkQueue(); var other = new TextWorkQueue();
        var resumed = new CountDownLatch(1); var otherDone = new CountDownLatch(1);
        var errors = new java.util.concurrent.ConcurrentLinkedQueue<Throwable>();
        paused.pause();
        try {
            paused.submit(snapshot(), (text, failure) -> {
                try {
                    assertNull(failure); assertEquals("https://example.test/", text.url()); assertEquals("HTTP", text.stage());
                    var config = new TextDetectionConfig(); config.dictionaryEnabled = true;
                    config.rulesCsv = "测试正文,示例正文,错别字,提示,\n";
                    assertTrue(new TextDetectionEngine(config).inspect(text).hasFindings());
                } catch (Throwable ex) { errors.add(ex); }
                finally { resumed.countDown(); }
            });
            other.submit(snapshot(), (text, failure) -> otherDone.countDown());
            assertTrue(otherDone.await(3, TimeUnit.SECONDS)); assertEquals(1, resumed.getCount());
            assertEquals(1, paused.queued()); paused.resume();
            assertTrue(resumed.await(3, TimeUnit.SECONDS)); assertTrue(errors.toString(), errors.isEmpty());
        } finally {
            paused.shutdownNow(); other.shutdownNow();
            assertTrue(paused.awaitTermination(5, TimeUnit.SECONDS));
            assertTrue(other.awaitTermination(5, TimeUnit.SECONDS));
        }
    }
}
