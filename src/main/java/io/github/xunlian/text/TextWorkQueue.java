package io.github.xunlian.text;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * 将待校对正文暂存到磁盘，由全局两个工作线程公平消费各站点任务。
 * 内存仅保留任务索引；断点恢复由爬虫保存的未完成页面地址负责。
 *
 * @author zanghaibin
 */
public final class TextWorkQueue {
    private static final Object GATE = new Object();
    private static final Set<TextWorkQueue> QUEUES = new LinkedHashSet<>();
    private static final Gson JSON = new Gson();
    private static final long MAX_BYTES = 512L * 1024 * 1024;
    private static final int MAX_TASKS = 100_000;
    private static long storedBytes;
    private static int storedTasks;
    private static boolean workersStarted;
    private final ArrayDeque<Job> jobs = new ArrayDeque<>();
    private final Set<Thread> active = new HashSet<>();
    private Path directory;
    private boolean paused, closed;

    /**
     * 保存磁盘快照位置及回调，不在队列中持有页面正文。
     * @author zanghaibin
     */
    private record Job(Path file, long bytes,
            BiConsumer<TextDetectionEngine.PreparedText, Exception> action) {}

    public void submit(TextDetectionEngine.PreparedText text,
            BiConsumer<TextDetectionEngine.PreparedText, Exception> action) {
        byte[] data = JSON.toJson(text).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        synchronized (GATE) {
            if (closed) throw new RejectedExecutionException("校对队列已停止");
            if (storedTasks >= MAX_TASKS || data.length > MAX_BYTES - storedBytes)
                throw new RejectedExecutionException("校对暂存已达到容量上限，页面需重新校对");
            Path file = null;
            try {
                if (directory == null) directory = Files.createTempDirectory("xunlian-text-");
                file = Files.createTempFile(directory, "page-", ".json");
                Files.write(file, data);
            } catch (IOException ex) {
                if (file != null) delete(file);
                cleanDirectory();
                throw new RejectedExecutionException("无法暂存校对文本，页面需重新校对", ex);
            }
            jobs.add(new Job(file, data.length, action));
            storedBytes += data.length; storedTasks++;
            QUEUES.add(this);
            if (!workersStarted) {
                workersStarted = true;
                for (int i = 1; i <= 2; i++) {
                    Thread worker = new Thread(TextWorkQueue::work, "text-worker-" + i);
                    worker.setDaemon(true); worker.start();
                }
            }
            GATE.notifyAll();
        }
    }

    public void pause() { synchronized (GATE) { paused = true; } }
    public void resume() { synchronized (GATE) { paused = false; GATE.notifyAll(); } }
    public int queued() { synchronized (GATE) { return jobs.size(); } }
    public boolean isIdle() { synchronized (GATE) { return active.isEmpty(); } }
    public void shutdown() { synchronized (GATE) { closed = true; } }

    /** 仅取消本站任务，不打断其他站点共享的工作线程。 */
    public int shutdownNow() {
        synchronized (GATE) {
            closed = true;
            int dropped = jobs.size();
            for (Job job : jobs) discard(job);
            jobs.clear(); QUEUES.remove(this);
            for (Thread thread : active) thread.interrupt();
            cleanDirectory(); GATE.notifyAll();
            return dropped;
        }
    }

    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        synchronized (GATE) {
            while (!jobs.isEmpty() || !active.isEmpty()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) return false;
                TimeUnit.NANOSECONDS.timedWait(GATE, remaining);
            }
            return true;
        }
    }

    private static void work() {
        while (true) {
            TextWorkQueue owner = null;
            Job job;
            synchronized (GATE) {
                while (owner == null) {
                    for (TextWorkQueue queue : QUEUES) {
                        if (!queue.paused && !queue.jobs.isEmpty()) { owner = queue; break; }
                    }
                    if (owner == null) {
                        try { GATE.wait(); }
                        catch (InterruptedException ignored) { /* 上一站点的停止不终止共享线程。 */ }
                    }
                }
                QUEUES.remove(owner);
                job = owner.jobs.removeFirst();
                if (!owner.jobs.isEmpty()) QUEUES.add(owner);
                owner.active.add(Thread.currentThread());
            }
            try {
                TextDetectionEngine.PreparedText text = null;
                Exception failure = null;
                try { text = JSON.fromJson(Files.readString(job.file), TextDetectionEngine.PreparedText.class); }
                catch (Exception ex) { failure = ex; }
                job.action.accept(text, failure);
            } catch (Throwable ex) {
                io.github.xunlian.util.AppLog.error("校对任务执行失败", ex);
            } finally {
                synchronized (GATE) {
                    owner.active.remove(Thread.currentThread());
                    discard(job); owner.cleanDirectory();
                    Thread.interrupted();
                    GATE.notifyAll();
                }
            }
        }
    }

    private static void discard(Job job) {
        delete(job.file); storedBytes -= job.bytes; storedTasks--;
    }
    private void cleanDirectory() {
        if (directory != null && jobs.isEmpty() && active.isEmpty()) {
            delete(directory); directory = null;
        }
    }
    private static void delete(Path file) {
        try { Files.deleteIfExists(file); }
        catch (IOException ex) { io.github.xunlian.util.AppLog.error("清理校对暂存失败", ex); }
    }
}
