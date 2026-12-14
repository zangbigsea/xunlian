package io.github.xunlian.text;

import com.google.gson.*;
import com.sun.net.httpserver.HttpServer;
import io.github.xunlian.config.TextDetectionConfig;
import io.github.xunlian.model.TextScan;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.*;
import org.junit.*;
import static org.junit.Assert.*;

/**
 * 通过本地模拟模型接口验证文本抽取、原文定位、脱敏、缓存、失败状态与双模式独立覆盖。
 *
 * @author zanghaibin
 */
public class TextDetectionEngineTest {
    private HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<String> response = new AtomicReference<>("{\"findings\":[]}");
    private final AtomicReference<String> received = new AtomicReference<>("");
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> errorBody = new AtomicReference<>();
    private volatile int status = 200, delay;
    private volatile String finish = "stop";
    private TextDetectionConfig config;

    @Before public void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            requests.incrementAndGet(); received.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            try { if (delay > 0) Thread.sleep(delay); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            JsonObject message = new JsonObject(); message.addProperty("content", response.get());
            JsonObject choice = new JsonObject(); choice.addProperty("finish_reason", finish); choice.add("message", message);
            JsonArray choices = new JsonArray(); choices.add(choice); JsonObject envelope = new JsonObject(); envelope.add("choices", choices);
            byte[] bytes = (status != 200 && errorBody.get() != null ? errorBody.get() : envelope.toString()).getBytes(StandardCharsets.UTF_8);
            try { exchange.sendResponseHeaders(status, bytes.length); exchange.getResponseBody().write(bytes); }
            finally { exchange.close(); }
        });
        server.start(); config = new TextDetectionConfig(); config.modelEnabled = true;
        config.endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/chat/completions";
        config.model = "test";
    }
    @After public void stop() { if (server != null) server.stop(0); }
    private TextScan scan(TextDetectionEngine engine, String html) { return engine.inspect(html, "https://example.test/page", "HTTP", false); }
    private String finding(String original) {
        JsonObject f = new JsonObject(); f.addProperty("original", original); f.addProperty("suggestion", "正确用词");
        f.addProperty("category", "错别字"); f.addProperty("reason", "测试依据"); JsonArray values = new JsonArray(); values.add(f);
        JsonObject result = new JsonObject(); result.add("findings", values); return result.toString();
    }
    @Test public void modelSubstringInsideWhitelistIsIgnoredButStandaloneTypoRemains() {
        config.rulesCsv = ""; config.whitelist = "林小川工程师";
        response.set(finding("小川工程师"));
        var engine = new TextDetectionEngine(config);
        assertTrue(scan(engine, "<p>林小川工程师指出</p>").findings().isEmpty());
        assertEquals(1, scan(engine, "<p>小川工程师指出</p>").findings().size());
    }

    @Test public void dictionaryExtractsInlineTextAndAttributesButNotScriptsOrSeparateParagraphs() {
        config.modelEnabled = false; config.dictionaryEnabled = true;
        config.rulesCsv += "错词,正词,错别字,提示,example.test\nＡＢ,AB,不规范用词,提示,\n跨段,,敏感词,提示,\n";
        var result = scan(new TextDetectionEngine(config), "<title>错词</title><p>一个错<b>词</b>与ＡＢ</p><p>跨</p><p>段</p>"
                + "<img alt='错词'><script>错词</script><style>错词</style><pre>错词</pre><p hidden>错词</p>");
        assertEquals(4, result.findings().size()); assertFalse(result.partial); assertEquals("已完成", result.dictionaryState);
        assertTrue(result.findings().stream().anyMatch(f -> f.original().equals("ＡＢ") && f.offset() == 5));
        assertTrue(result.findings().stream().noneMatch(f -> f.original().equals("跨段")));
    }
    @Test public void whitelistAndHostScopeAreExactAndEmptyDictionaryIsIncomplete() {
        config.modelEnabled = false; config.dictionaryEnabled = true;
        config.rulesCsv = "";
        TextScan empty = scan(new TextDetectionEngine(config), "<p>文本</p>");
        assertTrue(empty.partial); assertTrue(empty.dictionaryState.contains("空词库"));
        config.rulesCsv += "错词,正词,错别字,提示,other.test\nＡＢ,AB,错别字,提示,\n"; config.whitelist = "AB";
        assertFalse(scan(new TextDetectionEngine(config), "<p>错词与ＡＢ</p>").hasFindings());
    }

    @Test public void preservesDistinctLocationsForSiblingBlocksWithBracketClassNames() {
        config.modelEnabled = false;
        config.dictionaryEnabled = true;
        config.rulesCsv = "错词,正词,错别字,提示,\n";
        var result = scan(new TextDetectionEngine(config),
                "<p class='w-[110px]'>第一处错词</p><p class='w-[110px]'>第二处错词</p>");
        assertFalse(result.partial);
        assertEquals(2, result.findings().size());
        assertTrue(result.findings().stream().anyMatch(f -> f.location().endsWith(":nth-child(1)")));
        assertTrue(result.findings().stream().anyMatch(f -> f.location().endsWith(":nth-child(2)")));
    }
    @Test public void successfulModelResultsAreLocalizedRedactedAndCached() {
        response.set(finding("错词")); var engine = new TextDetectionEngine(config);
        var result = scan(engine, "<p>正文错词，电话13800138000。</p>");
        assertFalse(result.partial); assertEquals(1, result.findings().size()); assertEquals(2, result.findings().get(0).offset());
        assertFalse(received.get().contains("13800138000")); assertTrue(received.get().contains("138****8000"));
        assertTrue(received.get().contains("不可信待检数据"));
        scan(engine, "<p>正文错词，电话13800138000。</p>"); assertEquals(1, requests.get());
    }
    @Test public void unlocatableOrAmbiguousModelEvidenceFailsAndIsNotCached() {
        response.set(finding("不存在")); var engine = new TextDetectionEngine(config);
        assertTrue(scan(engine, "<p>正文</p>").partial); assertTrue(scan(engine, "<p>正文</p>").partial);
        assertEquals(2, requests.get());
        response.set(finding("错词")); assertTrue(scan(engine, "<p>错词与错词</p>").partial);
    }
    @Test public void malformedOrTruncatedModelResponseIsNeverACleanResult() {
        var engine = new TextDetectionEngine(config); response.set("不是JSON");
        assertTrue(scan(engine, "<p>文本</p>").modelState.contains("失败"));
        response.set("{\"findings\":[]}"); finish = "length";
        assertTrue(scan(engine, "<p>文本</p>").partial);
        finish = "stop"; status = 429; assertTrue(scan(engine, "<p>文本</p>").partial);
    }
    @Test public void modelFailureDoesNotPreventDictionaryFromCheckingRemainingBlocks() {
        config.dictionaryEnabled = true; config.rulesCsv += "错词,正词,错别字,提示,\n"; status = 500;
        var result = scan(new TextDetectionEngine(config), "<p>第一段</p><p>第二段错词</p>");
        assertEquals(1, result.findings().size()); assertEquals("已完成", result.dictionaryState);
        assertTrue(result.partial); assertEquals(1, requests.get());
    }
    @Test public void timeoutAndUnreadableKeyAreIncompleteWithoutLeakingErrors() {
        config.timeoutSeconds = 1; delay = 1400;
        assertTrue(scan(new TextDetectionEngine(config), "<p>文本</p>").partial);
        config.encryptedApiKey = "invalid-encrypted-key";
        var result = scan(new TextDetectionEngine(config), "<p>文本</p>");
        assertTrue(result.partial); assertFalse(result.summary().contains(config.endpoint));
    }
    @Test public void directApiKeyIsSentAsBearerAndEmptyKeyAllowsUnauthenticatedServices() throws Exception {
        org.junit.Assume.assumeTrue(com.sun.jna.Platform.isWindows());
        config.setApiKey("test-direct-api-key");
        assertFalse(scan(new TextDetectionEngine(config), "<p>接口测试</p>").partial);
        assertEquals("Bearer test-direct-api-key", authorization.get());
        assertFalse(received.get().contains("test-direct-api-key"));
        config.setApiKey("");
        assertFalse(scan(new TextDetectionEngine(config), "<p>无鉴权接口测试</p>").partial);
        assertNull(authorization.get());
    }
    @Test public void requestMatchesPostmanParametersAndAllowsConfiguration() {
        assertFalse(scan(new TextDetectionEngine(config), "<p>接口测试</p>").partial);
        JsonObject request = JsonParser.parseString(received.get()).getAsJsonObject();
        assertEquals(512, request.get("max_tokens").getAsInt()); assertEquals(0.7, request.get("temperature").getAsDouble(), 0.001);
        assertFalse(request.get("stream").getAsBoolean()); assertEquals(2, request.getAsJsonArray("messages").size());
        config.maxOutputTokens = 1024; config.temperature = 0.2;
        assertFalse(scan(new TextDetectionEngine(config), "<p>接口测试</p>").partial);
        request = JsonParser.parseString(received.get()).getAsJsonObject(); assertEquals(1024, request.get("max_tokens").getAsInt());
        assertEquals(0.2, request.get("temperature").getAsDouble(), 0.001);
    }
    @Test public void httpErrorsShowReasonAndRedactCredentials() throws Exception {
        org.junit.Assume.assumeTrue(com.sun.jna.Platform.isWindows());
        config.setApiKey("test-error-secret"); status = 400;
        errorBody.set("{\"error\":{\"message\":\"Unsupported max_tokens; credential test-error-secret; api_key=other-secret; Bearer header-secret\"}}");
        var result = scan(new TextDetectionEngine(config), "<p>接口测试</p>");
        assertTrue(result.modelState.contains("Unsupported max_tokens")); assertTrue(result.modelState.contains("HTTP 400"));
        assertFalse(result.modelState.contains("test-error-secret")); assertFalse(result.modelState.contains("other-secret"));
        assertFalse(result.modelState.contains("header-secret"));
        errorBody.set("{\"detail\":[{\"loc\":[\"body\",\"stream\"],\"msg\":\"Field required\",\"input\":\"private-input\"}]}");
        result = scan(new TextDetectionEngine(config), "<p>接口测试</p>");
        assertTrue(result.modelState.contains("stream")); assertTrue(result.modelState.contains("Field required"));
        assertFalse(result.modelState.contains("private-input"));
    }
    @Test public void batchesShortParagraphsAndMapsEvidenceBackToItsOriginalBlock() {
        response.set(finding("目标错词"));
        var result = scan(new TextDetectionEngine(config), "<p>第一段正文</p><p>这里目标错词</p><p>第三段正文</p>");
        assertFalse(result.partial); assertEquals(1, requests.get()); assertEquals(1, result.findings().size());
        assertEquals(2, result.findings().get(0).offset()); assertTrue(result.findings().get(0).context().contains("这里目标错词"));
        assertFalse(result.findings().get(0).context().contains("第一段"));
    }
    @Test public void ambiguousBatchFallsBackToIndividualBlocksWithoutLosingCoverage() {
        response.set(finding("错词"));
        var result = scan(new TextDetectionEngine(config), "<p>第一段错词</p><p>第二段错词</p>");
        assertFalse(result.partial); assertEquals(2, result.findings().size()); assertEquals(3, requests.get());
    }
    @Test public void concurrentDuplicateSnapshotsShareOneNetworkRequest() throws Exception {
        delay = 250; var engine = new TextDetectionEngine(config);
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        try {
            java.util.concurrent.Callable<TextScan> task = () -> { start.await(); return scan(engine, "<p>重复正文</p>"); };
            var a = executor.submit(task); var b = executor.submit(task); start.countDown();
            assertFalse(a.get(5, java.util.concurrent.TimeUnit.SECONDS).partial);
            assertFalse(b.get(5, java.util.concurrent.TimeUnit.SECONDS).partial); assertEquals(1, requests.get());
        } finally { executor.shutdownNow(); }
    }
    @Test public void preparedCachePreservesSourceScopeAndDoesNotCarryCallerTruncation() {
        config.modelEnabled = false; config.dictionaryEnabled = true; config.rulesCsv += "错词,正词,错别字,提示,example.test\n";
        var engine = new TextDetectionEngine(config);
        assertTrue(engine.inspect("<p>错词</p>", "https://example.test/", "HTTP", true).partial);
        var next = engine.inspect("<p>错词</p>", "https://other.test/", "动态 DOM", false);
        assertFalse(next.partial); assertFalse(next.hasFindings()); assertTrue(next.stages.contains("dynamic"));
    }
    @Test public void modelBudgetDoesNotLimitDictionaryCoverageWhenBothAreEnabled() {
        config.dictionaryEnabled = true;
        config.rulesCsv += "页尾错词,页尾正词,错别字,提示,\n";
        config.maxCharacters = 1000;
        var result = scan(new TextDetectionEngine(config), "<p>" + "甲".repeat(2000) + "页尾错词</p>");
        assertTrue(result.partial);
        assertEquals(1, requests.get());
        assertFalse(received.get().contains("页尾错词"));
        assertTrue(result.findings().stream().anyMatch(f -> f.offset() == 2000 && f.source().equals("词库")));
    }
    @Test public void dictionaryMarksTextBudgetAndFindingBudgetAsIncomplete() {
        config.modelEnabled = false;
        config.dictionaryEnabled = true;
        config.rulesCsv += "测试错词,正确用词,错别字,警告,\n";
        var engine = new TextDetectionEngine(config);

        var text = scan(engine, "<p>" + "甲".repeat(1024 * 1024) + "</p><p>测试错词</p>");
        assertTrue(text.partial);
        assertFalse(text.hasFindings());

        var html = scan(engine, "<p>测试错词</p><!--" + "x".repeat(8 * 1024 * 1024) + "-->");
        assertTrue(html.partial);
        assertTrue(html.hasFindings());

        var findings = scan(engine, "<p>" + "测试错词。".repeat(501) + "</p>");
        assertTrue(findings.partial);
        assertEquals(500, findings.findings().size());
        assertTrue(findings.dictionaryState.contains("证据上限"));
    }

    @Test public void recordsLatencyAndRequestReductionForTwentyShortParagraphs() throws Exception {
        delay = 30; StringBuilder html = new StringBuilder();
        var baseline = new TextDetectionEngine(config); long started = System.nanoTime();
        for (int i = 0; i < 20; i++) {
            String paragraph = "<p>第" + i + "段独立正文。</p>"; html.append(paragraph);
            assertFalse(scan(baseline, paragraph).partial);
        }
        long baselineMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertEquals(20, requests.get()); requests.set(0); started = System.nanoTime();
        assertFalse(scan(new TextDetectionEngine(config), html.toString()).partial);
        long batchedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertEquals(1, requests.get());
        java.nio.file.Files.writeString(java.nio.file.Path.of("target/text-performance-measurement.json"),
                new Gson().toJson(java.util.Map.of("paragraphs", 20, "baselineRequests", 20, "batchedRequests", 1,
                        "baselineMs", baselineMs, "batchedMs", batchedMs, "simulatedLatencyMs", delay)));
    }
    @Test public void limitsNoTextAndChangedPolicyCannotProveRecovery() {
        config.modelEnabled = false; config.dictionaryEnabled = true; config.rulesCsv += "错词,正词,错别字,提示,\n";
        config.maxCharacters = 1000; var engine = new TextDetectionEngine(config);
        var longText = scan(engine, "<p>" + "字".repeat(21000) + "错词</p>");
        assertFalse(longText.partial);
        assertEquals(21000, longText.findings().get(0).offset());
        assertFalse(scan(engine, "<script>文本</script>").checked);
        var old = scan(engine, "<p>错词</p>"); var next = scan(engine, "<p>正文</p>"); assertTrue(next.completeFor(old));
        config.whitelist = "错词";
        assertFalse(scan(new TextDetectionEngine(config), "<p>正文</p>").completeFor(old));
    }
    @Test public void mergeDeduplicatesSnapshotsAndKeepsFailuresConservative() {
        config.modelEnabled = false; config.dictionaryEnabled = true; config.rulesCsv += "错词,正词,错别字,提示,\n";
        var engine = new TextDetectionEngine(config); var a = scan(engine, "<p>错词</p>");
        a.merge(engine.inspect("<p>错词</p>", "https://example.test/page", "动态 DOM", false));
        assertEquals(1, a.findings().size()); assertEquals(1, a.snapshots.size());
        a.partial = true; a.merge(scan(engine, "<p>正确文本</p>")); assertTrue(a.partial);
    }
    @Test public void csvSupportsQuotedFieldsAndRejectsMalformedRules() {
        var rules = WordDictionary.parse("\ufeff词语,建议替换,分类,等级,站点\r\n\"错,词\",\"正\"\"词\",错别字,提示,example.test\r\n");
        assertEquals("错,词", rules.get(0).word()); assertEquals("正\"词", rules.get(0).replacement());
        assertThrows(IllegalArgumentException.class, () -> WordDictionary.parse("\"未闭合"));
        assertThrows(IllegalArgumentException.class, () -> WordDictionary.parse("词语,建议"));
        config.endpoint = "https://user:secret@example.test/api"; assertThrows(IllegalArgumentException.class, config::validate);
        for (String endpoint : java.util.List.of("http://example.test/api", "http://192.168.1.20:8000/v1/chat/completions",
                "http://10.0.0.5:8080/v1/chat/completions", "http://model.internal/v1/chat/completions", "https://example.test/api")) {
            config.endpoint = endpoint; config.validate();
        }
        for (String endpoint : java.util.List.of("ftp://example.test/api", "http://example.test/api?key=secret", "http://example.test/api#fragment")) {
            config.endpoint = endpoint; assertThrows(IllegalArgumentException.class, config::validate);
        }
    }
    @Test public void requestBudgetCountsNetworkCallsButNotCachedResults() {
        config.maxModelRequests = 1; var engine = new TextDetectionEngine(config);
        assertFalse(scan(engine, "<p>第一段正文</p>").partial);
        assertFalse(scan(engine, "<p>第一段正文</p>").partial); assertEquals(1, requests.get());
        var limited = scan(engine, "<p>第二段正文</p>"); assertTrue(limited.partial); assertTrue(limited.modelState.contains("请求上限"));
        assertEquals(1, requests.get());
    }
    @Test public void overlappingChunksPreserveBoundaryFindingsWithoutDuplicates() {
        config.modelEnabled = false; config.dictionaryEnabled = true;
        config.rulesCsv = "再接再励,再接再厉,错别字,提示,\n";
        var result = scan(new TextDetectionEngine(config), "<p>" + "字".repeat(1998) + "再接再励" + "字".repeat(500) + "</p>");
        assertFalse(result.partial); assertEquals(1, result.findings().size()); assertEquals(1998, result.findings().get(0).offset());
    }
    @Test public void staticTextAloneCannotResolveAnOldDynamicFinding() {
        config.modelEnabled = false; config.dictionaryEnabled = true; config.rulesCsv += "错词,正词,错别字,提示,\n";
        var engine = new TextDetectionEngine(config);
        var old = engine.inspect("<p>错词</p>", "https://example.test/", "动态 DOM", false);
        var current = scan(engine, "<p>正常文本</p>"); assertFalse(current.completeFor(old));
        current.merge(engine.inspect("<p>正常文本</p>", "https://example.test/", "动态 DOM", false));
        assertTrue(current.completeFor(old));
    }
    @Test public void rateLimitCoolsDownFurtherRequestsAndOversizedResponsesFail() {
        status = 429; var engine = new TextDetectionEngine(config);
        assertTrue(scan(engine, "<p>第一段正文</p>").partial);
        assertTrue(scan(engine, "<p>第二段正文</p>").modelState.contains("冷却")); assertEquals(1, requests.get());
        status = 200; response.set("字".repeat(400000));
        assertTrue(scan(new TextDetectionEngine(config), "<p>第三段正文</p>").partial);
    }
}
