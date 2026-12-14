package io.github.xunlian.util;

import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * URL 规范化工具：去掉 #锚点、统一大小写、去默认端口、编码非法字符， 保证同一个地址只会被检查一次。
 *
 * @author zanghaibin
 */
public final class UrlUtil {

    private UrlUtil() {}

    /** 只计算去重键，原始检测地址保持不变；参数名按 URL 解码后精确匹配。 */
    public static String dedupKey(String url, String ignored) {
        if (ignored == null || ignored.isBlank()) return url;
        java.util.Set<String> names = new java.util.HashSet<>();
        ignored.lines().map(String::trim).filter(x -> !x.isEmpty() && !x.startsWith("#")).forEach(names::add);
        try {
            URI uri = URI.create(url);
            String query = uri.getRawQuery();
            if (query == null) return url;
            java.util.List<String> retained = new java.util.ArrayList<>();
            for (String part : query.split("&", -1)) {
                String rawName = part.contains("=") ? part.substring(0, part.indexOf('=')) : part;
                String name = java.net.URLDecoder.decode(rawName, StandardCharsets.UTF_8);
                if (!names.contains(name)) retained.add(part);
            }
            String base = url.substring(0, url.indexOf('?'));
            return retained.isEmpty() ? base : base + "?" + String.join("&", retained);
        } catch (IllegalArgumentException ex) { return url; }
    }

    /** 把相对地址解析为绝对地址 */
    public static String resolve(String base, String relative) {
        try {
            return normalize(new URL(new URL(base), relative.trim()).toString());
        } catch (Exception e) {
            return null;
        }
    }

    /** 规范化 URL；非 http/https 或无法解析时返回 null */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        raw = raw.trim();
        if (raw.isEmpty()) {
            return null;
        }
        int hash = raw.indexOf('#');
        if (hash >= 0) {
            raw = raw.substring(0, hash);
        }
        try {
            URI u = new URI(encodeIllegal(raw));
            String scheme = u.getScheme();
            if (scheme == null) {
                return null;
            }
            scheme = scheme.toLowerCase();
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return null;
            }
            String host = u.getHost();
            if (host == null || host.isEmpty()) {
                return null;
            }
            host = host.toLowerCase();
            int port = u.getPort();
            if (("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443)) {
                port = -1;
            }
            String path = u.getRawPath();
            if (path == null || path.isEmpty()) {
                path = "/";
            }
            path = removeDotSegments(path);
            StringBuilder sb = new StringBuilder(scheme).append("://").append(host);
            if (port != -1) {
                sb.append(':').append(port);
            }
            sb.append(path);
            if (u.getRawQuery() != null) {
                sb.append('?').append(u.getRawQuery());
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** 按浏览器的 HTTP 路径语义消除点段，向上越过根目录时停留在根目录。 */
    private static String removeDotSegments(String path) {
        String[] segments = path.split("/", -1);
        for (int i = 0; i < segments.length; i++) {
            String dots = segments[i].replaceAll("(?i)%2e", ".");
            if (dots.equals(".") || dots.equals("..")) segments[i] = dots;
        }
        String input = String.join("/", segments);
        StringBuilder output = new StringBuilder();
        while (!input.isEmpty()) {
            if (input.startsWith("../")) input = input.substring(3);
            else if (input.startsWith("./")) input = input.substring(2);
            else if (input.startsWith("/./")) input = input.substring(2);
            else if (input.equals("/.")) input = "/";
            else if (input.startsWith("/../") || input.equals("/..")) {
                input = input.equals("/..") ? "/" : input.substring(3);
                int slash = output.lastIndexOf("/");
                output.setLength(Math.max(0, slash));
            } else if (input.equals(".") || input.equals("..")) input = "";
            else {
                int slash = input.indexOf('/', input.startsWith("/") ? 1 : 0);
                int end = slash < 0 ? input.length() : slash;
                output.append(input, 0, end);
                input = input.substring(end);
            }
        }
        return output.toString();
    }

    /** 规范化用户输入；未填写协议时保留裸地址，以便执行时自动选择协议。 */
    public static String normalizeInput(String raw) {
        if (raw == null || raw.isBlank()) return null;
        raw = raw.trim();
        boolean explicit = raw.matches("(?i)^https?://.*");
        String normalized = normalize(explicit ? raw : "https://" + raw);
        return normalized == null || explicit
                ? normalized
                : normalized.substring("https://".length());
    }

    /** 提取 URL 或未带协议的网址中的主机名；无法解析时返回空字符串。 */
    public static String hostOf(String url) {
        try {
            return new URI(url.contains("://") ? url : "https://" + url).getHost().toLowerCase();
        } catch (Exception e) {
            return "";
        }
    }

    /** 非根目录且以斜杠结尾的入口显式限定巡检目录。 */
    public static String siteDirectory(String normalizedEntry) {
        String path = URI.create(normalizedEntry).getRawPath();
        return path != null && path.length() > 1 && path.endsWith("/") ? path : "";
    }

    /** 保留历史域名标识，并区分同一域名下的不同目录站点。 */
    public static String siteLabel(String entry) {
        String normalized = normalize(entry == null || entry.matches("(?i)^https?://.*")
                ? entry : "https://" + entry);
        return normalized == null ? "" : hostOf(normalized) + siteDirectory(normalized);
    }

    public static boolean withinSiteDirectory(String url, String directory) {
        if (directory.isEmpty()) return true;
        String normalized = normalize(url);
        if (normalized == null) return false;
        String path = URI.create(normalized).getRawPath();
        return path.startsWith(directory) || (path.length() == directory.length() - 1
                && directory.startsWith(path));
    }

    /** 判断是否同站（忽略 www. 前缀） */
    public static boolean sameSite(String hostA, String hostB) {
        return stripWww(hostA).equals(stripWww(hostB));
    }

    /** 返回常规浏览器 HTTPS-First 策略可自动升级的公开域名地址；显式端口、IP、本地或保留测试域名不升级。 */
    public static String httpsUpgradeOf(String url) {
        String normalized = normalize(url);
        if (normalized == null || !normalized.startsWith("http://")) return null;
        try {
            URI uri = URI.create(normalized);
            if (uri.getPort() != -1 || !isUpgradablePublicHost(uri.getHost())) return null;
            return "https://" + normalized.substring("http://".length());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static boolean isUpgradablePublicHost(String host) {
        if (host == null || !host.contains(".") || host.startsWith("[") || host.contains(":")) return false;
        if (host.matches("\\d+(?:\\.\\d+){3}")) return false;
        return !host.equals("localhost")
                && !host.endsWith(".localhost")
                && !host.endsWith(".local")
                && !host.endsWith(".internal")
                && !host.endsWith(".test")
                && !host.endsWith(".invalid");
    }

    private static String stripWww(String h) {
        if (h == null) {
            return "";
        }
        return h.startsWith("www.") ? h.substring(4) : h;
    }

    /** 对空格、中文等 URI 不允许的字符做百分号编码，已编码的 %XX 保持不变 */
    static String encodeIllegal(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%') {
                if (i + 2 < s.length() && isHex(s.charAt(i + 1)) && isHex(s.charAt(i + 2))) {
                    sb.append(c);
                } else {
                    sb.append("%25");
                }
            } else if (c > 32 && c < 127 && "\"<>\\^`{|}".indexOf(c) < 0) {
                sb.append(c);
            } else {
                byte[] bytes = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                if (Character.isHighSurrogate(c) && i + 1 < s.length()) {
                    bytes = s.substring(i, i + 2).getBytes(StandardCharsets.UTF_8);
                    i++;
                }
                for (byte b : bytes) {
                    sb.append('%').append(String.format("%02X", b & 0xff));
                }
            }
        }
        return sb.toString();
    }

    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }
}
