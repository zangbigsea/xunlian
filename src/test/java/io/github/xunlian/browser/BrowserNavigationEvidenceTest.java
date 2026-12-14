package io.github.xunlian.browser;

import static org.junit.Assert.*;

import org.junit.Test;

/**
 * 验证空页面导航诊断区分文档响应与客户端拦截，且不泄露响应头。
 *
 * @author zanghaibin
 */
public class BrowserNavigationEvidenceTest {
    @Test
    public void recordsClientBlockingReason() {
        String event =
                "{\"message\":{\"method\":\"Network.loadingFailed\",\"params\":{\"type\":\"Document\",\"errorText\":\"net::ERR_BLOCKED_BY_CLIENT\",\"blockedReason\":\"other\"}}}";
        String evidence = BrowserPool.documentEventEvidence(event);
        assertTrue(evidence.contains("ERR_BLOCKED_BY_CLIENT"));
        assertTrue(evidence.contains("other"));
    }

    @Test
    public void documentResponseExcludesHeaders() {
        String event =
                "{\"message\":{\"method\":\"Network.responseReceived\",\"params\":{\"type\":\"Document\",\"response\":{\"status\":200,\"url\":\"http://example.test/\",\"mimeType\":\"text/html\",\"headers\":{\"Set-Cookie\":\"secret\"}}}}}";
        String evidence = BrowserPool.documentEventEvidence(event);
        assertTrue(evidence.contains("200"));
        assertTrue(evidence.contains("text/html"));
        assertFalse(evidence.contains("secret"));
        assertNull(BrowserPool.documentEventEvidence(event.replace("Document", "Image")));
    }
}
