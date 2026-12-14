package io.github.xunlian.browser;

import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import org.openqa.selenium.bidi.BiDi;
import org.openqa.selenium.bidi.Command;
import org.openqa.selenium.bidi.Event;
import org.openqa.selenium.firefox.FirefoxDriver;
import org.openqa.selenium.json.Json;

/**
 * 将 Firefox WebDriver BiDi 网络事件转换为现有采集器事件，保留真实状态码及主文档证据。
 *
 * @author zanghaibin
 */
final class FirefoxNetwork {
    private final Queue<String> events = new ArrayBlockingQueue<>(15000);
    private final Map<String, Integer> documents = new HashMap<>();
    private final BiDi bidi;
    private final String context;
    private volatile boolean overflow;
    private volatile String page;
    private final FirefoxDriver driver;

    FirefoxNetwork(FirefoxDriver driver, String hook) {
        this.driver = driver;
        bidi = driver.getBiDi();
        context = driver.getWindowHandle();
        for (String event : List.of("network.beforeRequestSent", "network.responseStarted",
                "network.responseCompleted", "network.fetchError"))
            bidi.addListener(new Event<Map<String, Object>>(event, m -> m), m -> accept(event, m));
        bidi.send(new Command<>("script.addPreloadScript",
                Map.of("functionDeclaration", "() => {" + hook + "}")));
    }

    private synchronized void accept(String event, Map<String, Object> data) {
        if (!(data.get("request") instanceof Map<?, ?> request)) return;
        String id = String.valueOf(request.get("request"));
        String url = String.valueOf(request.get("url"));
        boolean document = data.get("navigation") != null;
        String type = document ? "Document" : "Fetch";
        if (!document && request.get("destination") instanceof String dest && !dest.isEmpty()) return;
        Map<String, Object> params = new HashMap<>();
        params.put("requestId", id); params.put("type", type);
        params.put("documentURL", page == null ? url : page);
        if (event.equals("network.beforeRequestSent")) {
            params.put("request", Map.of("url", url, "method", request.get("method")));
            emit("Network.requestWillBeSent", params);
        } else if (data.get("response") instanceof Map<?, ?> response) {
            int status = ((Number) response.get("status")).intValue();
            params.put("response", Map.of("url", response.get("url"), "status", status,
                    "mimeType", response.get("mimeType") == null ? "" : response.get("mimeType")));
            if (document && context.equals(data.get("context"))) documents.put(io.github.xunlian.util.UrlUtil.normalize(url), status);
            emit("Network.responseReceived", params);
            if (event.equals("network.responseCompleted")) emit("Network.loadingFinished", params);
        } else if (event.equals("network.fetchError")) {
            params.put("errorText", String.valueOf(data.get("errorText")));
            emit("Network.loadingFailed", params);
        }
    }

    private void emit(String method, Map<String, Object> params) {
        if (!events.offer(new Json().toJson(Map.of("message", Map.of("method", method, "params", params)))))
            overflow = true;
    }

    synchronized void reset(String page) { this.page = page; events.clear(); documents.clear(); overflow = false; }
    synchronized int status(String url) { return documents.getOrDefault(io.github.xunlian.util.UrlUtil.normalize(url), -1); }
    void drain(BrowserNetworkCollector collector) {
        if (events.isEmpty()) {
            if (overflow) collector.markUnavailable();
            return;
        }
        Object raw = driver.executeScript("return {types:window.__lcRequestTypes||{},pending:window.__lcPending||0};");
        Map<?, ?> state = raw instanceof Map<?, ?> m ? m : Map.of();
        Map<?, ?> types = state.get("types") instanceof Map<?, ?> m ? m : Map.of();
        int count = events.size();
        for (int i=0; i<count; i++) {
            String event = events.poll();
            if (event == null) break;
            Map<?, ?> envelope = new Json().toType(event, Map.class);
            Map<?, ?> message = (Map<?, ?>) envelope.get("message");
            Map<String, Object> params = (Map<String, Object>) message.get("params");
            if ("Network.loadingFinished".equals(message.get("method"))
                    && state.get("pending") instanceof Number n && n.intValue()>0) {
                if (!events.offer(event)) overflow = true;
                continue;
            }
            if (params.get("request") instanceof Map<?, ?> request) {
                Object type = types.get(request.get("method") + " " + request.get("url"));
                if (type != null && !"Document".equals(params.get("type"))) params.put("type", type);
                event = new Json().toJson(envelope);
            }
            collector.accept(event);
        }
        if (overflow) collector.markUnavailable();
    }
}
