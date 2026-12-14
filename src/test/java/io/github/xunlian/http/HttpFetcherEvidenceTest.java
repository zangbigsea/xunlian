package io.github.xunlian.http;

import static org.junit.Assert.*;

import io.github.xunlian.model.LinkRecord;

import org.junit.Test;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

/**
 * 通过可控连接验证 CSS 正文读取、错误正文证据采集与访问限制分类。
 *
 * @author zanghaibin
 */
public class HttpFetcherEvidenceTest {
    @Test
    public void explainsInterruptedResponsesAndPreservesDiagnostics() {
        for (IOException failure :
                new IOException[] {
                    new SocketException("Unexpected end of file from server"),
                    new EOFException(),
                    new SocketException("Connection reset"),
                    new SocketException("Socket closed"),
                    new IOException("read failed")
                }) {
            HttpFetcher fetcher =
                    new HttpFetcher(1000, true) {
                        @Override
                        protected HttpURLConnection open(String url, String method)
                                throws IOException {
                            throw failure;
                        }
                    };
            var response = fetcher.request("https://example.test/image.png", "GET", false);
            assertEquals(-1, response.status);
            assertTrue(response.retryable);
            assertTrue(response.needsBrowserReview());
            assertEquals(LinkRecord.Level.WARN, record(response).level);
            assertTrue(response.error.contains("建议稍后重试或使用浏览器核实"));
            assertTrue(response.error.contains("原始错误：" + failure.getClass().getSimpleName()));
            if (failure instanceof EOFException
                    || String.valueOf(failure.getMessage()).contains("Unexpected end")) {
                assertTrue(response.error.contains("连接提前关闭"));
            }
            if (failure.getMessage() != null)
                assertTrue(response.error.contains(failure.getMessage()));
        }
    }

    @Test
    public void interruptedBodyCanRequireBrowserReviewAfterStatusWasReceived() {
        var response = new HttpFetcher.Response();
        response.status = 200;
        response.error = "连接提前关闭，未能取得完整响应";
        response.retryable = true;
        assertTrue(response.needsBrowserReview());
        LinkRecord record = record(response);
        assertEquals(response.error, record.httpFailure);
        assertFalse(record.accessSummary().contains("访问成功"));
    }

    @Test
    public void certificateValidationFailureIsNotAHandshakeDisconnection() {
        HttpFetcher fetcher = new HttpFetcher(1000, false) {
            @Override
            protected HttpURLConnection open(String url, String method) throws IOException {
                throw new javax.net.ssl.SSLHandshakeException("PKIX path building failed");
            }
        };
        var response = fetcher.request("https://example.test/", "GET", true);
        assertFalse(response.retryable);
        assertFalse(response.needsBrowserReview());
        assertFalse(response.tlsHandshakeInterrupted);
        assertEquals(LinkRecord.Level.BROKEN, record(response).level);
    }

    @Test
    public void readsStylesheetBodyForResourceTraversal() {
        HttpFetcher.Response response =
                request(200, "text/css; charset=UTF-8", "@import 'more.css';", true);
        assertTrue(response.isCss());
        assertEquals("@import 'more.css';", new String(response.body, StandardCharsets.UTF_8));
    }

    @Test
    public void cookieChallenge521IsWarningAndRequestsBrowserReview() {
        HttpFetcher.Response response =
                request(
                        521,
                        "text/html",
                        "<script>document.cookie='token';location.href=location.pathname</script>",
                        false);
        assertEquals(521, response.status);
        assertTrue(response.needsBrowserReview());
        assertNotNull(response.responseSnippet);
        assertEquals(LinkRecord.Level.WARN, record(response).level);
    }

    @Test
    public void edgeOne567RequestsReviewEvenWithoutErrorBody() {
        HttpFetcher fetcher = new HttpFetcher(1000, false) {
            @Override
            protected HttpURLConnection open(String url, String method) throws IOException {
                return new StubConnection(new URL(url), 567, "text/html", "") {
                    @Override
                    public InputStream getErrorStream() {
                        return null;
                    }

                    @Override
                    public String getHeaderField(String name) {
                        return name.equalsIgnoreCase("Server") ? "TencentEdgeOne" : null;
                    }
                };
            }
        };
        var response = fetcher.request("https://example.test/photo.jpg", "GET", false);
        assertEquals(567, response.status);
        assertTrue(response.needsBrowserReview());
        assertEquals(LinkRecord.Level.WARN, record(response).level);
        assertTrue(record(response).error.contains("EdgeOne"));
        var unknown = request(567, "text/html", "<h1>Upstream error</h1>", false);
        assertTrue(unknown.needsBrowserReview());
        assertNull(unknown.accessRestriction);
        assertEquals(LinkRecord.Level.BROKEN, record(unknown).level);
    }

    @Test
    public void ordinaryServerErrorsNeedReviewWithoutAssumingAnAccessRestriction() {
        for (int code : new int[] {500, 502, 503, 504, 521}) {
            HttpFetcher.Response response =
                    request(code, "text/html", "<h1>Upstream server unavailable</h1>", false);
            assertTrue(response.needsBrowserReview());
            assertNull(response.accessRestriction);
            assertEquals(LinkRecord.Level.BROKEN, record(response).level);
        }
    }

    @Test
    public void nonstandard430NeedsConfirmationWithoutInventingSuccess() {
        HttpFetcher.Response response = request(430, "text/html", "Forbidden", false);
        assertTrue(response.needsBrowserReview());
        assertEquals(430, record(response).status);
        assertEquals(LinkRecord.Level.WARN, record(response).level);
    }

    @Test
    public void diagnosticCaptureIsBoundedAndDoesNotReplace404() {
        HttpFetcher.Response response = request(404, "text/html", "x".repeat(100000), false);
        assertEquals(1024, response.responseSnippet.length());
        assertEquals(404, response.status);
        assertFalse(response.needsBrowserReview());
        assertEquals(LinkRecord.Level.BROKEN, record(response).level);
    }

    @Test
    public void explainsSniFailureWithoutInventingHttpStatusOrDowngrading() {
        var urls = new java.util.ArrayList<String>();
        HttpFetcher fetcher =
                new HttpFetcher(1000, true) {
                    @Override
                    protected HttpURLConnection open(String url, String method) throws IOException {
                        urls.add(url);
                        throw new javax.net.ssl.SSLHandshakeException(
                                "Received fatal alert: unrecognized_name");
                    }
                };
        HttpFetcher.Response response = fetcher.request("https://example.test/", "GET", true);
        assertEquals(-1, response.status);
        assertTrue(response.error.contains("SNI"));
        assertTrue(response.sniRejected);
        assertTrue(response.error.contains("http://"));
        assertTrue(response.error.contains("unrecognized_name"));
        assertEquals(java.util.List.of("https://example.test/"), urls);
        assertEquals(LinkRecord.Level.BROKEN, record(response).level);
    }

    @Test
    public void otherSslErrorsRetainTheirActualCause() {
        HttpFetcher fetcher =
                new HttpFetcher(1000, false) {
                    @Override
                    protected HttpURLConnection open(String url, String method) throws IOException {
                        throw new javax.net.ssl.SSLHandshakeException("PKIX path building failed");
                    }
                };
        HttpFetcher.Response response = fetcher.request("https://example.test/", "GET", true);
        assertTrue(response.error.contains("PKIX"));
        assertFalse(response.needsBrowserReview());
        assertFalse(response.error.contains("SNI"));
        assertEquals(-1, response.status);
    }

    private LinkRecord record(HttpFetcher.Response response) {
        LinkRecord record = new LinkRecord("https://example.test/", true);
        record.apply(response);
        return record;
    }

    private HttpFetcher.Response request(
            int status, String contentType, String content, boolean read) {
        HttpFetcher fetcher =
                new HttpFetcher(1000, false) {
                    @Override
                    protected HttpURLConnection open(String url, String method) throws IOException {
                        return new StubConnection(new URL(url), status, contentType, content);
                    }
                };
        return fetcher.request("https://example.test/main.css", "GET", read);
    }

    /**
     * 提供独立于网络环境的响应流和状态码。
     *
     * @author zanghaibin
     */
    private static class StubConnection extends HttpURLConnection {
        private final int code;
        private final String type;
        private final byte[] content;

        StubConnection(URL url, int code, String type, String content) {
            super(url);
            this.code = code;
            this.type = type;
            this.content = content.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public int getResponseCode() {
            return code;
        }

        @Override
        public String getContentType() {
            return type;
        }

        @Override
        public long getContentLengthLong() {
            return content.length;
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(content);
        }

        @Override
        public InputStream getErrorStream() {
            return new ByteArrayInputStream(content);
        }

        @Override
        public String getHeaderField(String name) {
            return null;
        }

        @Override
        public void connect() {}

        @Override
        public void disconnect() {}

        @Override
        public boolean usingProxy() {
            return false;
        }
    }
}
