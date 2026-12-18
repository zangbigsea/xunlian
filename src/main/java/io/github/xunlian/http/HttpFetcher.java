package io.github.xunlian.http;

import io.github.xunlian.util.UrlUtil;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import java.net.ConnectException;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.security.cert.X509Certificate;
import java.util.HashSet;
import java.util.Set;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 基于 HttpURLConnection 的 HTTP 请求器。 手动跟随重定向（可检测重定向循环、http->https 跳转）， 自动维护 Cookie 会话（防止每次请求新建
 * JSESSIONID 触发反爬）， 并检测政府/门户网站常见的“HTTP 200 但 Content-Length: 0 空响应”反爬限流。
 *
 * @author zanghaibin
 */
public class HttpFetcher {

    private static final int MAX_REDIRECTS = 10;
    private static final int MAX_BODY = 5 * 1024 * 1024;
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    static {
        // 全局启用 Cookie 管理，保持 JSESSIONID 等会话，避免每次请求生成新 Session 触发 WAF 封禁
        if (CookieHandler.getDefault() == null) {
            CookieHandler.setDefault(new CookieManager(null, CookiePolicy.ACCEPT_ALL));
        }
    }

    private final int timeoutMs;
    private final boolean insecure;
    private static SSLSocketFactory trustAllFactory;

    public HttpFetcher(int timeoutMs, boolean insecure) {
        this.timeoutMs = timeoutMs;
        this.insecure = insecure;
    }

    /**
     * 保存一次 HTTP 请求的状态、响应内容和访问限制等诊断信息。
     *
     * @author zanghaibin
     */
    public static class Response {
        public int status = -1;
        public String finalUrl;
        public String contentType;
        public String charset;
        public String error;

        /** 非致命警告（例如 HTTP 200 但返回 0 字节空内容，通常是被反爬限流） */
        public String warning;

        public String retryAfter;
        public boolean retryable;
        public byte[] body;
        public boolean bodyTruncated;
        public long elapsedMs;
        public String accessRestriction;
        public String responseSnippet;
        public String server;
        public boolean sniRejected;
        public boolean tlsHandshakeInterrupted;

        /** HTTP 重试结束后，判断该结果是否需要独立的浏览器访问证据。 */
        public boolean needsBrowserReview() {
            if (error != null && retryable) return true;
            if (accessRestriction != null || warning != null || status >= 500 && status < 600) return true;
            return switch (status) {
                case 401, 403, 412, 429, 430, 999 -> true;
                default -> false;
            };
        }

        /** 根据响应内容类型判断是否为 CSS。 */
        public boolean isCss() {
            if (contentType != null
                    && contentType.toLowerCase(java.util.Locale.ROOT).contains("text/css"))
                return true;
            return finalUrl != null
                    && finalUrl.split("[?#]", 2)[0]
                            .toLowerCase(java.util.Locale.ROOT)
                            .endsWith(".css")
                    && !isHtml(contentType);
        }

        /** 判断 HTTP 状态是否表示请求成功。 */
        public boolean isOk() {
            return error == null && warning == null && status >= 200 && status < 400;
        }
    }

    /**
     * @param readBody 为 true 时若响应是 HTML（或无 Content-Type 的网页请求）则读取页面内容
     */
    public Response request(String url, String method, boolean readBody) {
        Response resp = new Response();
        long start = System.currentTimeMillis();
        String current = url;
        Set<String> visited = new HashSet<>();
        try {
            for (int i = 0; ; i++) {
                if (!visited.add(current)) {
                    resp.error = "重定向循环";
                    break;
                }
                if (i > MAX_REDIRECTS) {
                    resp.error = "重定向次数过多";
                    break;
                }
                HttpURLConnection c = open(current, method);
                int code;
                try {
                    code = c.getResponseCode();
                } catch (IOException e) {
                    c.disconnect();
                    throw e;
                }
                resp.status = code;
                resp.finalUrl = current;
                if (code == -1) {
                    resp.error = "无效的 HTTP 响应";
                    c.disconnect();
                    break;
                }
                if (code >= 300 && code < 400 && code != 304) {
                    String loc = c.getHeaderField("Location");
                    c.disconnect();
                    if (loc == null) {
                        break;
                    }
                    String next = UrlUtil.normalize(UrlUtil.resolve(current, loc));
                    if (next == null) {
                        resp.error = "无效的重定向地址: " + loc;
                        break;
                    }
                    current = next;
                    continue;
                }
                resp.contentType = c.getContentType();
                resp.server = c.getHeaderField("Server");
                resp.accessRestriction = AccessChallenge.detect(code, null, resp.server);
                resp.retryAfter = c.getHeaderField("Retry-After");
                long contentLen = c.getContentLengthLong();

                if ("GET".equalsIgnoreCase(method) && code >= 200 && code < 300) {
                    if (readBody
                            && (isText(resp.contentType)
                                    || resp.isCss()
                                    || (resp.contentType == null && looksLikePageUrl(current)))) {
                        try (InputStream in =
                                decodeStream(c.getInputStream(), c.getContentEncoding())) {
                            resp.body = readLimited(in, MAX_BODY);
                            resp.bodyTruncated = resp.body.length >= MAX_BODY;
                        }
                        resp.charset = charsetOf(resp.contentType);
                        if (resp.body.length == 0 && !resp.isCss()) {
                            resp.warning = "返回空内容(HTTP 200, 0字节，可能被反爬限流)";
                            resp.retryable = true;
                        }
                    } else {
                        if (contentLen == 0 && looksLikePageUrl(current)) {
                            resp.warning = "返回空内容(HTTP 200, 0字节，可能被反爬限流)";
                            resp.retryable = true;
                        }
                        c.disconnect();
                    }
                } else {
                    if ("GET".equalsIgnoreCase(method) && code >= 400) {
                        // 只读取有限的错误正文作为验证证据，普通 5xx 不因状态码而被当作反爬。
                        try (InputStream rawError = c.getErrorStream();
                                InputStream in =
                                        decodeStream(rawError, c.getContentEncoding())) {
                            if (in != null) {
                                byte[] bytes = readLimited(in, 64 * 1024);
                                if (readBody && (isText(resp.contentType) || resp.contentType == null)) {
                                    resp.body = bytes;
                                    resp.charset = charsetOf(resp.contentType);
                                    resp.bodyTruncated = bytes.length >= 64 * 1024;
                                }
                                String charset = charsetOf(resp.contentType);
                                String text =
                                        new String(
                                                bytes,
                                                charset == null
                                                        ? java.nio.charset.StandardCharsets.UTF_8
                                                        : java.nio.charset.Charset.forName(
                                                                charset));
                                resp.responseSnippet =
                                        text.substring(0, Math.min(text.length(), 1024));
                                resp.accessRestriction = AccessChallenge.detect(code, text, resp.server);
                            }
                        } catch (IOException ignored) {
                            // 已收到有效状态码，诊断正文读取失败不替换原始 HTTP 结果。
                        }
                    }
                    c.disconnect();
                }
                break;
            }
        } catch (UnknownHostException e) {
            resp.error = "域名无法解析(DNS失败)";
        } catch (SocketTimeoutException e) {
            resp.error = "连接/读取超时";
            resp.retryable = true;
        } catch (ConnectException e) {
            resp.error = "无法连接: " + e.getMessage();
            resp.retryable = true;
        } catch (SSLException e) {
            if (e.getMessage() != null && e.getMessage().contains("unrecognized_name")) {
                resp.sniRejected = true;
                resp.error =
                        "服务器拒绝该域名的 HTTPS 握手（SNI 名称不被接受）。"
                                + "请核对网站协议和域名；若仅提供 HTTP，请明确输入 http:// 地址。"
                                + "原始错误："
                                + e.getMessage();
            } else if (e instanceof SSLHandshakeException
                    && (e.getCause() instanceof EOFException
                            || "Remote host terminated the handshake".equals(e.getMessage()))) {
                resp.tlsHandshakeInterrupted = true;
                resp.retryable = true;
                resp.error = "HTTPS 握手时连接被对端关闭，未取得 HTTP 响应。原始错误：" + e.getMessage();
            } else {
                resp.error = "SSL证书/握手错误: " + e.getMessage();
            }
        } catch (IOException e) {
            resp.error = describeIoFailure(e);
            resp.retryable = true;
        } catch (Exception e) {
            resp.error = "请求异常: " + e;
        }
        if (resp.finalUrl == null) {
            resp.finalUrl = url;
        }
        resp.elapsedMs = System.currentTimeMillis() - start;
        return resp;
    }

    /** 将连接中断转换为可读说明，同时保留原始异常以便排查。 */
    private static String describeIoFailure(IOException error) {
        String detail = String.valueOf(error.getMessage()).toLowerCase(java.util.Locale.ROOT);
        String explanation;
        if (error instanceof java.io.EOFException || detail.contains("unexpected end of file")) {
            explanation = "连接提前关闭，未能取得完整响应";
        } else if (detail.contains("connection reset")) {
            explanation = "连接被重置，本次请求未能完成";
        } else if (error instanceof java.net.SocketException) {
            explanation = "网络连接异常，本次请求未能完成";
        } else {
            explanation = "读取网站响应失败";
        }
        return explanation
                + "。这不等同于链接不存在，建议稍后重试或使用浏览器核实。原始错误："
                + error.getClass().getSimpleName()
                + ": "
                + error.getMessage();
    }

    protected HttpURLConnection open(String url, String method) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        if (insecure && c instanceof HttpsURLConnection) {
            HttpsURLConnection hc = (HttpsURLConnection) c;
            hc.setSSLSocketFactory(trustAll());
            hc.setHostnameVerifier(ALL_HOSTS);
        }
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setRequestMethod(method);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty(
                "Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
        c.setRequestProperty("Accept-Encoding", "gzip, deflate");
        return c;
    }

    private static boolean isHtml(String ct) {
        return ct != null
                && (ct.toLowerCase().contains("text/html") || ct.toLowerCase().contains("xhtml"));
    }

    private static boolean looksLikePageUrl(String u) {
        if (u == null) {
            return false;
        }
        String p = u.toLowerCase();
        int q = p.indexOf('?');
        if (q >= 0) {
            p = p.substring(0, q);
        }
        return p.endsWith("/")
                || p.endsWith(".html")
                || p.endsWith(".htm")
                || p.endsWith(".shtml")
                || p.endsWith(".jhtml")
                || p.endsWith(".jsp")
                || p.endsWith(".php")
                || p.endsWith(".aspx");
    }

    private static String charsetOf(String ct) {
        if (ct == null) {
            return null;
        }
        for (String part : ct.split(";")) {
            part = part.trim();
            if (part.toLowerCase().startsWith("charset=")) {
                String cs = part.substring(8).replace("\"", "").trim();
                try {
                    java.nio.charset.Charset.forName(cs);
                    return cs;
                } catch (Exception e) {
                    return null;
                }
            }
        }
        return null;
    }

    private static boolean isText(String contentType) {
        if (contentType == null) return false;
        String type = contentType.toLowerCase(java.util.Locale.ROOT);
        return type.startsWith("text/") || type.contains("json") || type.contains("xml")
                || type.contains("javascript");
    }

    private static InputStream decodeStream(InputStream raw, String contentEncoding)
            throws IOException {
        if (raw == null || contentEncoding == null || contentEncoding.isBlank()) {
            return raw;
        }
        String[] encodings = contentEncoding.split(",");
        InputStream stream = raw;
        for (int i = encodings.length - 1; i >= 0; i--) {
            String enc = encodings[i].trim().toLowerCase(java.util.Locale.ROOT);
            if (enc.isEmpty() || "identity".equals(enc)) {
                continue;
            }
            if ("gzip".equals(enc) || "x-gzip".equals(enc)) {
                stream = new GZIPInputStream(stream);
            } else if ("deflate".equals(enc)) {
                stream = openDeflateStream(stream);
            }
        }
        return stream;
    }

    /** 兼容标准 zlib 头（RFC 1950）和无头 raw deflate（RFC 1951）两种常见实现。 */
    private static InputStream openDeflateStream(InputStream stream) throws IOException {
        PushbackInputStream pb = new PushbackInputStream(stream, 2);
        byte[] header = new byte[2];
        int read = pb.read(header);
        if (read <= 0) {
            return pb;
        }
        pb.unread(header, 0, read);
        boolean zlibHeader = false;
        if (read == 2) {
            int b0 = header[0] & 0xFF;
            int b1 = header[1] & 0xFF;
            zlibHeader = (b0 & 0x0F) == 8 && (((b0 << 8) | b1) % 31 == 0);
        }
        return new InflaterInputStream(pb, new Inflater(!zlibHeader));
    }

    private static byte[] readLimited(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(64 * 1024, maxBytes));
        byte[] buf = new byte[16 * 1024];
        int total = 0;
        while (total < maxBytes) {
            int toRead = Math.min(buf.length, maxBytes - total);
            int n = in.read(buf, 0, toRead);
            if (n == -1) {
                break;
            }
            out.write(buf, 0, n);
            total += n;
        }
        return out.toByteArray();
    }

    private static final HostnameVerifier ALL_HOSTS = (h, s) -> true;

    private static synchronized SSLSocketFactory trustAll() {
        if (trustAllFactory == null) {
            try {
                TrustManager[] tm = {
                    new X509TrustManager() {
                        public void checkClientTrusted(X509Certificate[] c, String a) {}

                        public void checkServerTrusted(X509Certificate[] c, String a) {}

                        public X509Certificate[] getAcceptedIssuers() {
                            return new X509Certificate[0];
                        }
                    }
                };
                SSLContext ctx = SSLContext.getInstance("TLS");
                ctx.init(null, tm, new java.security.SecureRandom());
                trustAllFactory = ctx.getSocketFactory();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        return trustAllFactory;
    }
}
