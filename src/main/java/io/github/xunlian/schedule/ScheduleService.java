package io.github.xunlian.schedule;

import io.github.xunlian.storage.ScheduleStore;

import java.io.IOException;
import java.time.Instant;
import java.util.*;

/**
 * 在单一调用线程中维护任务，空闲时领取最早到期任务，先保存执行游标再交给检测器。
 *
 * @author zanghaibin
 */
public class ScheduleService {
    private final ScheduleStore store;
    private List<ScheduledTask> tasks;

    public ScheduleService(ScheduleStore store) throws IOException {
        this.store = store;
        tasks = store.load();
    }

    /** 返回当前任务列表的不可修改快照。 */
    public List<ScheduledTask> tasks() {
        return List.copyOf(tasks);
    }

    /** 新增或替换任务，并持久化更新后的列表。 */
    public void put(ScheduledTask task) throws IOException {
        List<ScheduledTask> next = new ArrayList<>(tasks);
        next.removeIf(existing -> existing.id().equals(task.id()));
        next.add(task);
        replace(next);
    }

    /** 按任务标识删除任务并持久化变更。 */
    public void delete(String id) throws IOException {
        List<ScheduledTask> next = new ArrayList<>(tasks);
        next.removeIf(task -> task.id().equals(id));
        replace(next);
    }

    /** 在检测器空闲时领取到期任务并保存下一次执行时间。 */
    public Optional<ScheduledTask> claimDue(Instant now, boolean busy) throws IOException {
        if (busy) return Optional.empty();
        Optional<ScheduledTask> due =
                tasks.stream()
                        .filter(t -> t.enabled() && !t.nextRun().isAfter(now))
                        .min(Comparator.comparing(ScheduledTask::nextRun));
        if (due.isPresent()) put(due.get().afterDispatch(now));
        return due;
    }

    private void replace(List<ScheduledTask> next) throws IOException {
        store.save(next);
        tasks = next;
    }
}
