package io.github.xunlian.http;

/**
 * 为未指定协议的入口优先请求 HTTPS，仅在服务器明确拒绝 SNI 时尝试 HTTP。
 *
 * @author zanghaibin
 */
public final class StartProtocolResolver {
    private StartProtocolResolver() {}

    /** 对未指定协议的入口先尝试 HTTPS，必要时按策略回退到 HTTP。 */
    public static Result resolve(String httpsUrl, HttpFetcher fetcher) {
        HttpFetcher.Response https = fetcher.request(httpsUrl, "GET", true);
        if (!https.sniRejected) return new Result(httpsUrl, https, "自动选择 HTTPS：" + httpsUrl);
        String httpUrl = "http://" + httpsUrl.substring("https://".length());
        HttpFetcher.Response http = fetcher.request(httpUrl, "GET", true);
        if (http.status >= 100 && http.error == null) {
            return new Result(
                    httpUrl,
                    http,
                    "未指定协议；HTTPS 握手被拒绝，已自动选择 " + httpUrl + "。HTTPS 原因：" + https.error);
        }
        return new Result(
                httpsUrl,
                https,
                "未指定协议；HTTPS 握手被拒绝，尝试 HTTP 也失败：" + (http.error == null ? "无有效响应" : http.error));
    }

    /**
     * 保存选定入口、已获取的响应及协议选择证据，避免再次请求首页。
     *
     * @author zanghaibin
     */
    public record Result(String url, HttpFetcher.Response response, String detail) {}
}
