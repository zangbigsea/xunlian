package io.github.xunlian.browser;

import io.github.xunlian.util.UrlUtil;

import org.openqa.selenium.json.Json;

import java.util.*;

/**
 * 关联浏览器网络适配器中的 XHR/fetch 请求、重定向、响应和失败事件，保留实际请求方法及页面来源。
 *
 * @author zanghaibin
 */
public final class BrowserNetworkCollector {
    private static final int LIMIT = 5000;
    private final Map<String, BrowserNetworkRequest> active = new LinkedHashMap<>();
    private final List<BrowserNetworkRequest> finished = new ArrayList<>();
    private final String page;
    private final java.util.function.BiFunction<String, BrowserNetworkRequest,
            io.github.xunlian.model.ContentScan> contentReader;
    private boolean overflow;
    private boolean unavailable;
    private String documentEvidence = "未捕获到主文档响应";
    private String documentFailure;

    public BrowserNetworkCollector(String page) {
        this(page, null);
    }

    public BrowserNetworkCollector(String page,
            java.util.function.BiFunction<String, BrowserNetworkRequest,
                    io.github.xunlian.model.ContentScan> contentReader) {
        this.page = page;
        this.contentReader = contentReader;
    }

    String documentEvidence() {
        return documentEvidence + (documentFailure == null ? "" : "；" + documentFailure);
    }

    public void markUnavailable() {
        unavailable = true;
    }

    public String failureReason() {
        return unavailable
                ? "浏览器网络日志读取失败，接口采集结果不完整"
                : overflow ? "XHR/fetch 采集达到单页 5000 条上限，结果不完整" : null;
    }

    public boolean hasPending() {
        return !active.isEmpty();
    }

    public boolean overflow() {
        return overflow;
    }

    public void accept(String raw) {
        try {
            Map<?, ?> envelope = new Json().toType(raw, Map.class);
            if (!(envelope.get("message") instanceof Map<?, ?> message)
                    || !(message.get("params") instanceof Map<?, ?> params)) return;
            String event = String.valueOf(message.get("method"));
            if ("Document".equals(params.get("type"))) {
                String evidence = BrowserPool.documentEventEvidence(raw);
                if (evidence != null && evidence.startsWith("网络错误")) documentFailure = evidence;
                else if (evidence != null) documentEvidence = evidence;
            }
            String id = String.valueOf(params.get("requestId"));
            if ("Network.requestWillBeSent".equals(event)) {
                if (!"XHR".equals(params.get("type")) && !"Fetch".equals(params.get("type")))
                    return;
                if (!(params.get("request") instanceof Map<?, ?> request)) return;
                if (params.get("redirectResponse") instanceof Map<?, ?> redirect
                        && active.containsKey(id)) {
                    var previous = active.remove(id);
                    finish(response(previous, redirect, true, null));
                }
                if (active.size() + finished.size() >= LIMIT) {
                    overflow = true;
                    return;
                }
                String rawUrl = String.valueOf(request.get("url"));
                if (!rawUrl.matches("(?i)^https?://.*")) return;
                String url = UrlUtil.normalize(rawUrl);
                if (url == null) return;
                String source =
                        params.get("documentURL") instanceof String value
                                        && UrlUtil.normalize(value) != null
                                ? value
                                : page;
                active.put(
                        id,
                        new BrowserNetworkRequest(
                                url,
                                String.valueOf(request.get("method")),
                                String.valueOf(params.get("type")),
                                source,
                                -1,
                                null,
                                false,
                                null));
            } else if (active.containsKey(id)) {
                var request = active.get(id);
                if ("Network.responseReceived".equals(event)
                        && params.get("response") instanceof Map<?, ?> response) {
                    active.put(id, response(request, response, false, null));
                } else if ("Network.loadingFinished".equals(event)) {
                    active.remove(id);
                    var content = contentReader == null ? null : contentReader.apply(id, request);
                    finish(new BrowserNetworkRequest(request.url(), request.method(), request.type(),
                            request.source(), request.status(), request.mimeType(), true, null, content));
                } else if ("Network.loadingFailed".equals(event)) {
                    active.remove(id);
                    String error = String.valueOf(params.get("errorText"));
                    if (Boolean.TRUE.equals(params.get("canceled"))) error += "（浏览器取消）";
                    if (params.get("blockedReason") != null)
                        error += "；阻止原因=" + params.get("blockedReason");
                    if (params.get("corsErrorStatus") instanceof Map<?, ?> cors)
                        error += "；CORS=" + cors.get("corsError");
                    finish(
                            new BrowserNetworkRequest(
                                    request.url(),
                                    request.method(),
                                    request.type(),
                                    request.source(),
                                    request.status(),
                                    request.mimeType(),
                                    false,
                                    error));
                }
            }
        } catch (RuntimeException ignored) {
            /* 日志条目可能在导航中缺失，不能中断整个页面扫描。 */
        }
    }

    private BrowserNetworkRequest response(
            BrowserNetworkRequest request, Map<?, ?> response, boolean completed, String error) {
        int status = response.get("status") instanceof Number number ? number.intValue() : -1;
        String mime = response.get("mimeType") instanceof String value ? value : null;
        return new BrowserNetworkRequest(
                request.url(),
                request.method(),
                request.type(),
                request.source(),
                status,
                mime,
                completed,
                error);
    }

    private void finish(BrowserNetworkRequest request) {
        if (finished.size() < LIMIT) finished.add(request);
        else overflow = true;
    }

    public List<BrowserNetworkRequest> snapshot() {
        List<BrowserNetworkRequest> requests = new ArrayList<>(finished);
        requests.addAll(active.values());
        return List.copyOf(requests);
    }
}
