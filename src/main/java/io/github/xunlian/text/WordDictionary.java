package io.github.xunlian.text;

import java.util.*;

/**
 * 解析可导入导出的 UTF-8 CSV 词库，支持引号、逗号和字段内换行。
 *
 * @author zanghaibin
 */
public final class WordDictionary {
    /**
     * 描述词语规则及其建议、分类、等级和限定站点（主机名精确匹配）。
     * @author zanghaibin
     */
    public record Rule(String id, String word, String detectType, String category, String replacement,
            String description, String severity, String host) {
        public Rule(String word, String replacement, String category, String severity, String host) {
            this(UUID.nameUUIDFromBytes((word + "\0" + host).getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    .toString().replace("-", ""), word, "black", category, replacement, "词库规则命中", severity, host);
        }
    }
    public static final String HEADER = "id,word,detect_type,error_type,suggestion,suggestion_desc,error_level";

    public static String export(List<Rule> rules) {
        boolean scoped = rules.stream().anyMatch(rule -> !rule.host().isEmpty());
        StringBuilder csv = new StringBuilder(HEADER + (scoped ? ",host" : "") + "\n");
        for (Rule r : rules) {
            List<String> fields = new ArrayList<>(List.of(r.id(), r.word(), r.detectType(), r.category(),
                    r.replacement(), r.description(), r.severity()));
            if (scoped) fields.add(r.host());
            csv.append(fields.stream().map(WordDictionary::csvField).collect(java.util.stream.Collectors.joining(","))).append("\n");
        }
        return csv.toString();
    }

    private static String defaultRules;

    public static synchronized String defaults() {
        if (defaultRules != null) return defaultRules;
        try (var input = WordDictionary.class.getResourceAsStream("/default-detect-words.csv")) {
            if (input == null) throw new IllegalStateException("缺少初始化词库资源");
            defaultRules = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            return defaultRules;
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("初始化词库读取失败", ex);
        }
    }
    private WordDictionary() {}

    public static List<Rule> parse(String csv) {
        if (csv == null) throw new IllegalArgumentException("词库为空值");
        if (csv.length() > 64_000_000) throw new IllegalArgumentException("词库不能超过 6400 万字符");
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false, ended = false;
        char separator = csv.lines().findFirst().orElse("").contains("\t") ? '\t' : ',';
        for (int i = 0; i < csv.length(); i++) {
            char ch = csv.charAt(i);
            if (i == 0 && ch == '\ufeff') continue;
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < csv.length() && csv.charAt(i + 1) == '"') { field.append('"'); i++; }
                    else { quoted = false; ended = true; }
                } else field.append(ch);
            } else if (ch == separator || ch == '\n' || ch == '\r') {
                row.add(field.toString()); field.setLength(0); ended = false;
                if (ch != separator) {
                    rows.add(row); row = new ArrayList<>();
                    if (ch == '\r' && i + 1 < csv.length() && csv.charAt(i + 1) == '\n') i++;
                }
            } else if (ch == '"' && field.length() == 0 && !ended) quoted = true;
            else {
                if (ended || ch == '"') throw new IllegalArgumentException("词库 CSV 引号格式无效");
                field.append(ch);
            }
        }
        if (quoted) throw new IllegalArgumentException("词库 CSV 引号未闭合");
        row.add(field.toString()); rows.add(row);
        List<Rule> rules = new ArrayList<>();
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (List<String> cells : rows) {
            if (cells.stream().allMatch(String::isBlank)) continue;
            if (cells.equals(List.of("词语", "建议替换", "分类", "等级", "站点"))
                    || cells.size() >= 6 && (cells.get(0).equalsIgnoreCase("id") || cells.get(0).equalsIgnoreCase("word"))) continue;
            Rule rule;
            if (cells.size() == 5) {
                String host = cells.get(4).trim().toLowerCase(Locale.ROOT);
                if (!host.isEmpty() && !host.matches("[a-z0-9.-]+")) throw new IllegalArgumentException("词库站点应填写主机名，不包含协议和路径");
                rule = new Rule(cells.get(0), cells.get(1), cells.get(2).isBlank() ? "敏感词" : cells.get(2),
                        cells.get(3).isBlank() ? "提示" : cells.get(3), host);
            } else if (cells.size() >= 6 && cells.size() <= 8) {
                int offset = cells.size() == 6 ? 0 : 1;
                String word = cells.get(offset), type = cells.get(offset + 1).trim().toLowerCase(Locale.ROOT);
                if (type.equals("white")) type = "red";
                String id = offset == 0 || cells.get(0).isBlank()
                        ? UUID.nameUUIDFromBytes(String.join("\0", cells).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString().replace("-", "") : cells.get(0);
                rule = new Rule(id, word, type, cells.get(offset + 2), cells.get(offset + 3),
                        cells.get(offset + 4), cells.get(offset + 5), cells.size() == 8 ? cells.get(7) : "");
            } else throw new IllegalArgumentException("词库需要 id,word,detect_type,error_type,suggestion,suggestion_desc,error_level（可省略 id）");
            if (rule.id().length() > 32 || rule.word().isBlank() || rule.word().length() > 255
                    || rule.detectType().length() > 128 || rule.category().length() > 1024
                    || rule.replacement().length() > 255 || rule.description().length() > 2000 || rule.severity().length() > 16)
                throw new IllegalArgumentException("词库字段为空或超过 WCM_DETECT_WORD 字段长度限制");
            if (!Set.of("black", "red").contains(rule.detectType())) throw new IllegalArgumentException("红黑类型仅支持 black 或 red");
            if (!ids.add(rule.id())) throw new IllegalArgumentException("词库 ID 不能重复：" + rule.id());
            rules.add(rule);
        }
        return List.copyOf(rules);
    }

    /** 将词库代码转换为用户可读名称，未知值保持原样。 */
    public static String displayCode(String code) {
        if (code == null) return "";
        return switch (code) {
            case "black" -> "问题词";
            case "red", "white" -> "白名单";
            case "error" -> "错别字";
            case "sensitive" -> "敏感词";
            case "general" -> "一般";
            case "grave" -> "严重";
            default -> code;
        };
    }

    public static String csvField(String text) { return "\"" + text.replace("\"", "\"\"") + "\""; }
}
