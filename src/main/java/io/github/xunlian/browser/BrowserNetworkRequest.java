package io.github.xunlian.browser;

/**
 * 保存浏览器实际发出的接口请求及响应结果，不保存请求体或认证头，也不重放请求。
 *
 * @author zanghaibin
 */
public record BrowserNetworkRequest(
        String url,
        String method,
        String type,
        String source,
        int status,
        String mimeType,
        boolean completed,
        String failure,
        io.github.xunlian.model.ContentScan contentScan) {
    /** 兼容仅采集网络元数据的调用。 */
    public BrowserNetworkRequest(String url, String method, String type, String source,
            int status, String mimeType, boolean completed, String failure) {
        this(url, method, type, source, status, mimeType, completed, failure, null);
    }
}
