package io.github.xunlian.http;

import static org.junit.Assert.*;

import com.sun.net.httpserver.HttpServer;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

/**
 * 验证 HttpFetcher 的 gzip/deflate 请求头协商、透明解压与超大压缩流截断上限。
 *
 * @author zanghaibin
 */
public class HttpFetcherCompressionTest {

    private HttpServer server;
    private String baseUrl;
    private final AtomicReference<String> seenAcceptEncoding = new AtomicReference<>();

    @Before
    public void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/gzip", exchange -> {
            seenAcceptEncoding.set(exchange.getRequestHeaders().getFirst("Accept-Encoding"));
            byte[] payload = gzip("<html><body><a href='/ok'>巡链压缩测试</a></body></html>"
                    .getBytes(StandardCharsets.UTF_8));
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.getResponseHeaders().set("Content-Encoding", "gzip");
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.createContext("/deflate-zlib", exchange -> {
            byte[] payload = deflate("<html><body>标准Zlib压缩正文</body></html>"
                    .getBytes(StandardCharsets.UTF_8), false);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.getResponseHeaders().set("Content-Encoding", "deflate");
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.createContext("/deflate-raw", exchange -> {
            byte[] payload = deflate("<html><body>无头RawDeflate正文</body></html>"
                    .getBytes(StandardCharsets.UTF_8), true);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.getResponseHeaders().set("Content-Encoding", "deflate");
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.createContext("/error-gzip", exchange -> {
            byte[] payload = gzip("<html><script>document.cookie='acw_sc__v2=1';location.reload();</script></html>"
                    .getBytes(StandardCharsets.UTF_8));
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.getResponseHeaders().set("Content-Encoding", "gzip");
            exchange.sendResponseHeaders(412, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.createContext("/oversized-gzip", exchange -> {
            byte[] plain = "A".repeat(6 * 1024 * 1024).getBytes(StandardCharsets.UTF_8);
            byte[] payload = gzip(plain);
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
            exchange.getResponseHeaders().set("Content-Encoding", "gzip");
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @After
    public void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    public void negotiatesAndDecompressesGzipBody() {
        HttpFetcher fetcher = new HttpFetcher(5000, false);
        HttpFetcher.Response resp = fetcher.request(baseUrl + "/gzip", "GET", true);
        assertEquals(200, resp.status);
        assertNull(resp.error);
        assertNotNull(seenAcceptEncoding.get());
        assertTrue(seenAcceptEncoding.get().contains("gzip"));
        assertTrue(seenAcceptEncoding.get().contains("deflate"));
        assertEquals("<html><body><a href='/ok'>巡链压缩测试</a></body></html>",
                new String(resp.body, StandardCharsets.UTF_8));
        assertFalse(resp.bodyTruncated);
    }

    @Test
    public void decompressesBothZlibAndRawDeflateBodies() {
        HttpFetcher fetcher = new HttpFetcher(5000, false);
        HttpFetcher.Response zlibResp = fetcher.request(baseUrl + "/deflate-zlib", "GET", true);
        assertEquals(200, zlibResp.status);
        assertEquals("<html><body>标准Zlib压缩正文</body></html>",
                new String(zlibResp.body, StandardCharsets.UTF_8));

        HttpFetcher.Response rawResp = fetcher.request(baseUrl + "/deflate-raw", "GET", true);
        assertEquals(200, rawResp.status);
        assertEquals("<html><body>无头RawDeflate正文</body></html>",
                new String(rawResp.body, StandardCharsets.UTF_8));
    }

    @Test
    public void decompressesGzipErrorBodyForChallengeDetection() {
        HttpFetcher fetcher = new HttpFetcher(5000, false);
        HttpFetcher.Response resp = fetcher.request(baseUrl + "/error-gzip", "GET", true);
        assertEquals(412, resp.status);
        assertNotNull(resp.responseSnippet);
        assertTrue(resp.responseSnippet.contains("acw_sc__v2"));
        assertNotNull(resp.accessRestriction);
    }

    @Test
    public void capsDecompressedBodyToPreventMemoryExhaustion() {
        HttpFetcher fetcher = new HttpFetcher(5000, false);
        HttpFetcher.Response resp = fetcher.request(baseUrl + "/oversized-gzip", "GET", true);
        assertEquals(200, resp.status);
        assertNull(resp.error);
        assertEquals(5 * 1024 * 1024, resp.body.length);
        assertTrue(resp.bodyTruncated);
    }

    private static byte[] gzip(byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(data);
        }
        return out.toByteArray();
    }

    private static byte[] deflate(byte[] data, boolean nowrap) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, nowrap);
        try (DeflaterOutputStream dos = new DeflaterOutputStream(out, deflater)) {
            dos.write(data);
        } finally {
            deflater.end();
        }
        return out.toByteArray();
    }
}
