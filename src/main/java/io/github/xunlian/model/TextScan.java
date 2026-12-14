package io.github.xunlian.model;

import java.util.*;

/**
 * 保存网页校对证据和分模式覆盖状态，保守合并静态、动态页面结果。
 *
 * @author zanghaibin
 */
public final class TextScan {
    public boolean dictionaryEnabled, modelEnabled, checked, partial;
    public int pendingTasks;
    public String dictionaryState = "未启用", modelState = "未启用", policy = "";
    public final List<Finding> findings = new ArrayList<>();
    public final Set<String> snapshots = new LinkedHashSet<>();
    public final Set<String> stages = new LinkedHashSet<>();
    public final Map<String, String> reviews = new LinkedHashMap<>();
    public final Map<String, Set<String>> findingLocations = new LinkedHashMap<>();
    public synchronized void review(Finding finding, String decision) { reviews.put(reviewKey(finding), decision); }
    public synchronized String review(Finding finding) { return reviews.getOrDefault(reviewKey(finding), "待复核"); }
    private static String reviewKey(Finding finding) {
        return io.github.xunlian.text.TextDetectionEngine.hash(new com.google.gson.Gson().toJson(finding));
    }

    /**
     * 记录能定位到原始文本块的校对建议，模型输出始终作为疑似问题。
     * @author zanghaibin
     */
    public static final class Finding {
        public final String category, severity, original, suggestion, reason, context, location, source;
        public final int offset;
        public Finding(String category, String severity, String original, String suggestion,
                String reason, String context, String location, int offset, String source) {
            this.category = category; this.severity = severity; this.original = original; this.suggestion = suggestion;
            this.reason = reason; this.context = context; this.location = location; this.offset = offset; this.source = source;
        }
        public String category() { return category; }
        public String severity() { return severity; }
        public String original() { return original; }
        public String suggestion() { return suggestion; }
        public String reason() { return reason; }
        public String context() { return context; }
        public String location() { return location; }
        public int offset() { return offset; }
        public String source() { return source; }
        @Override public boolean equals(Object other) {
            return other instanceof Finding f && offset == f.offset && Objects.equals(category, f.category)
                    && Objects.equals(severity, f.severity) && Objects.equals(original, f.original)
                    && Objects.equals(suggestion, f.suggestion) && Objects.equals(reason, f.reason)
                    && Objects.equals(context, f.context) && Objects.equals(location, f.location) && Objects.equals(source, f.source);
        }
        @Override public int hashCode() { return Objects.hash(category, severity, original, suggestion, reason, context, location, offset, source); }
    }

    public synchronized boolean hasFindings() { return !findings.isEmpty(); }
    public synchronized List<Finding> findings() { return List.copyOf(findings); }
    public synchronized boolean findingLimitReached() {
        return findings.size() >= 500;
    }

    public synchronized void add(Finding finding) {
        if (findings.contains(finding)) return;
        for (Iterator<Finding> iterator = findings.iterator(); iterator.hasNext();) {
            Finding previous = iterator.next();
            if (Objects.equals(previous.category, finding.category) && Objects.equals(previous.original, finding.original)
                    && Objects.equals(previous.suggestion, finding.suggestion)
                    && Objects.equals(previous.source, finding.source)
                    && previous.offset == finding.offset && Objects.equals(domLocation(previous.location), domLocation(finding.location))) return;
            if ("词库".equals(finding.source) && Objects.equals(previous.source, finding.source)
                    && Objects.equals(previous.category, finding.category) && Objects.equals(previous.suggestion, finding.suggestion)
                    && Objects.equals(previous.location, finding.location)) {
                if (contains(previous, finding)) return;
                if (contains(finding, previous)) { iterator.remove(); findingLocations.remove(reviewKey(previous)); }
            }
        }
        if (findingLimitReached()) { partial = true; return; }
        findings.add(finding);
    }

    private static boolean contains(Finding outer, Finding inner) {
        int start = inner.offset - outer.offset;
        return start >= 0 && start + inner.original.length() <= outer.original.length()
                && outer.original.startsWith(inner.original, start);
    }

    /** 保留合并前的采集位置及各自偏移，主证据定位保持不变。 */
    public synchronized Set<String> locations(Finding finding) {
        Set<String> result = new LinkedHashSet<>();
        result.add(evidenceLocation(finding));
        result.addAll(findingLocations.getOrDefault(reviewKey(finding), Set.of()));
        return Collections.unmodifiableSet(result);
    }

    private static String evidenceLocation(Finding finding) {
        return finding.location + " / UTF-16偏移：" + finding.offset;
    }

    private static String occurrenceKey(Finding finding) {
        return String.join("\0", finding.category, finding.source, finding.original, finding.suggestion,
                finding.reason, finding.context.replaceAll("[\\s\\u00a0\\u3000]+", " ").strip());
    }
    private static String domLocation(String location) {
        int separator = location.indexOf(" / ");
        return separator < 0 ? location : location.substring(separator + 3);
    }
    public synchronized void merge(TextScan other) {
        if (other == null) return;
        if (!policy.isEmpty() && !policy.equals(other.policy)) partial = true;
        policy = other.policy;
        reviews.clear();
        dictionaryEnabled |= other.dictionaryEnabled; modelEnabled |= other.modelEnabled;
        checked |= other.checked; partial |= other.partial;
        dictionaryState = state(dictionaryState, other.dictionaryState);
        modelState = state(modelState, other.modelState);
        // 不同快照按相同内容出现次数的最大值合并，避免把同一快照内的多次真实出现折成一条。
        Map<String, List<Finding>> existing = new HashMap<>();
        for (Finding finding : findings) existing.computeIfAbsent(occurrenceKey(finding), key -> new ArrayList<>()).add(finding);
        Map<String, Integer> incoming = new HashMap<>();
        for (Finding finding : other.findings()) {
            String key = occurrenceKey(finding);
            int ordinal = incoming.merge(key, 1, Integer::sum) - 1;
            List<Finding> matches = existing.getOrDefault(key, List.of());
            Finding retained = ordinal < matches.size() ? matches.get(ordinal) : finding;
            if (retained == finding) add(finding);
            if (findings.contains(retained)) findingLocations.computeIfAbsent(reviewKey(retained), ignored -> new LinkedHashSet<>())
                    .addAll(other.locations(finding));
        }
        if (snapshots.size() + other.snapshots.size() <= 500) snapshots.addAll(other.snapshots);
        else partial = true;
        stages.addAll(other.stages);
    }
    private static String state(String previous, String next) {
        if (previous.contains("失败") || previous.contains("未完成") || previous.contains("空词库")) return previous;
        return next;
    }
    public synchronized boolean completeFor(TextScan old) {
        return checked && !partial && pendingTasks == 0 && Objects.equals(policy, old.policy)
                && (!old.stages.contains("dynamic") || stages.contains("dynamic"))
                && (!old.stages.contains("review") || stages.contains("review") || stages.contains("dynamic"))
                && (!old.dictionaryEnabled || dictionaryEnabled && "已完成".equals(dictionaryState))
                && (!old.modelEnabled || modelEnabled && "已完成".equals(modelState));
    }
    public synchronized String summary() {
        return "词库：" + dictionaryState + "；模型：" + modelState + "；疑似问题 " + findings.size() + " 条"
                + (pendingTasks > 0 ? "；等待校对 " + pendingTasks + " 个快照" : "")
                + (partial ? "；检测不完整" : !checked && pendingTasks == 0 ? "；未取得可检测文本" : "");
    }
}
