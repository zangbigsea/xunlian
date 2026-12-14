package io.github.xunlian.crawler;

import io.github.xunlian.util.UrlUtil;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 提取 CSS url(...) 与 @import 引用，跳过注释和普通字符串，解析 CSS 转义与相对路径。
 *
 * @author zanghaibin
 */
public final class CssLinkExtractor {
    private static final java.util.regex.Pattern VARIABLE_PATH =
            java.util.regex.Pattern.compile("(^|/)(?:\\$|@)[A-Za-z_][A-Za-z0-9_-]*(?=/|$)");

    private CssLinkExtractor() {}

    /** 从 CSS 中提取可解析的资源和导入地址，并基于来源地址解析。 */
    public static Set<String> extract(String css, String baseUrl) {
        Set<String> out = new LinkedHashSet<>();
        for (int i = 0; i < css.length(); ) {
            if (css.startsWith("/*", i)) {
                int end = css.indexOf("*/", i + 2);
                i = end < 0 ? css.length() : end + 2;
                continue;
            }
            char c = css.charAt(i);
            if (c == '\'' || c == '"') {
                i = quotedEnd(css, i);
                continue;
            }
            if (css.regionMatches(true, i, "@import", 0, 7) && boundary(css, i + 7)) {
                int start = spaces(css, i + 7);
                if (start < css.length()
                        && (css.charAt(start) == '\'' || css.charAt(start) == '"')) {
                    int end = quotedEnd(css, start);
                    add(out, baseUrl, css.substring(start + 1, Math.max(start + 1, end - 1)));
                    i = end;
                    continue;
                }
            }
            if (css.regionMatches(true, i, "url", 0, 3) && (i == 0 || boundary(css, i - 1))) {
                int open = spaces(css, i + 3);
                if (open < css.length() && css.charAt(open) == '(') {
                    int start = spaces(css, open + 1), end = start;
                    if (start < css.length()
                            && (css.charAt(start) == '\'' || css.charAt(start) == '"')) {
                        end = quotedEnd(css, start);
                        add(out, baseUrl, css.substring(start + 1, Math.max(start + 1, end - 1)));
                    } else {
                        while (end < css.length() && css.charAt(end) != ')') {
                            if (css.charAt(end) == '\\' && end + 1 < css.length()) end++;
                            end++;
                        }
                        add(out, baseUrl, css.substring(start, end));
                    }
                    i = Math.max(end, open + 1);
                    continue;
                }
            }
            i++;
        }
        return out;
    }

    private static int spaces(String css, int i) {
        while (i < css.length() && Character.isWhitespace(css.charAt(i))) i++;
        return i;
    }

    private static boolean boundary(String text, int i) {
        return i >= text.length()
                || !(Character.isLetterOrDigit(text.charAt(i))
                        || text.charAt(i) == '_'
                        || text.charAt(i) == '-');
    }

    private static int quotedEnd(String css, int start) {
        char quote = css.charAt(start);
        int i = start + 1;
        while (i < css.length()) {
            if (css.charAt(i) == '\\') i += 2;
            else if (css.charAt(i++) == quote) break;
        }
        return Math.min(i, css.length());
    }

    private static void add(Set<String> out, String base, String raw) {
        String value = unescape(raw.trim());
        if (value.isBlank() || value.startsWith("#") || isUnresolvedReference(value)) return;
        String normalized = UrlUtil.normalize(UrlUtil.resolve(base, value));
        if (normalized != null) out.add(normalized);
    }

    /** 未编译的预处理路径不是真实资源地址；查询参数中的普通 $ 字符不受影响。 */
    private static boolean isUnresolvedReference(String value) {
        if (value.contains("${")
                || value.contains("#{")
                || value.contains("@{")
                || value.contains("{{")) return true;
        String path = value.split("[?#]", 2)[0];
        String lower = path.toLowerCase(java.util.Locale.ROOT);
        return VARIABLE_PATH.matcher(path).find()
                || lower.startsWith("var(")
                || lower.startsWith("env(");
    }

    static String unescape(String raw) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c != '\\' || i + 1 == raw.length()) {
                out.append(c);
                continue;
            }
            c = raw.charAt(++i);
            if (c == '\n' || c == '\f') continue;
            if (c == '\r') {
                if (i + 1 < raw.length() && raw.charAt(i + 1) == '\n') i++;
                continue;
            }
            int start = i;
            while (i < raw.length() && i - start < 6 && Character.digit(raw.charAt(i), 16) >= 0)
                i++;
            if (i > start) {
                int point = Integer.parseInt(raw.substring(start, i), 16);
                out.appendCodePoint(
                        point == 0 || !Character.isValidCodePoint(point) ? 0xfffd : point);
                if (i < raw.length() && Character.isWhitespace(raw.charAt(i))) {
                    if (raw.charAt(i) == '\r' && i + 1 < raw.length() && raw.charAt(i + 1) == '\n')
                        i++;
                } else i--;
            } else out.append(c);
        }
        return out.toString();
    }
}
