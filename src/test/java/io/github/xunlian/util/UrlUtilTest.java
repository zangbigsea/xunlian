package io.github.xunlian.util;

import static org.junit.Assert.*;

import org.junit.Test;

/**
 * 验证相对资源路径与浏览器一致地解析点段，避免发送越过根目录的错误地址。
 *
 * @author zanghaibin
 */
public class UrlUtilTest {
    @Test
    public void resolvesReportedBannerAboveRoot() {
        assertEquals(
                "http://www.example.com/resources/images/bloc/enterprise-home/swiper-banner3.png",
                UrlUtil.resolve(
                        "http://www.example.com/bloc/bloc_site_home",
                        "../../resources/images/bloc/enterprise-home/swiper-banner3.png"));
    }

    @Test
    public void deduplicatesAbsoluteTraversalAndCanonicalUrl() {
        assertEquals(
                UrlUtil.normalize("http://example.test/resources/banner.png"),
                UrlUtil.normalize("http://example.test/../resources/banner.png"));
        assertEquals("http://example.test/", UrlUtil.normalize("http://example.test/../../.."));
    }

    @Test
    public void preservesQueryEscapedSlashesAndRepeatedSlashes() {
        assertEquals(
                "http://example.test/a//b%2Fc?q=/../x",
                UrlUtil.normalize("http://example.test/a//b%2Fc?q=/../x#anchor"));
        assertEquals("http://example.test/a/", UrlUtil.normalize("http://example.test/a/b/.."));
        assertEquals("http://example.test/a/", UrlUtil.normalize("http://example.test/a/."));
    }

    @Test
    public void resolvesEncodedDotSegmentsWithoutDecodingFilenames() {
        assertEquals(
                "http://example.test/banner.png",
                UrlUtil.normalize("http://example.test/a/%2e%2E/banner.png"));
        assertEquals(
                "http://example.test/a%2eb.png",
                UrlUtil.normalize("http://example.test/a%2eb.png"));
    }

    @Test
    public void upgradesOnlyEligiblePublicHttpUrlsToHttps() {
        assertEquals(
                "https://portal.example.org/",
                UrlUtil.httpsUpgradeOf("http://portal.example.org/"));
        assertEquals(
                "https://www.example.com/path?a=1",
                UrlUtil.httpsUpgradeOf("http://www.example.com:80/path?a=1#top"));
        assertNull(UrlUtil.httpsUpgradeOf("https://portal.example.org/"));
        assertNull(UrlUtil.httpsUpgradeOf("http://service.example.net:6070/"));
        assertNull(UrlUtil.httpsUpgradeOf("http://203.0.113.10/credit/"));
        assertNull(UrlUtil.httpsUpgradeOf("http://127.0.0.1:8080/page"));
        assertNull(UrlUtil.httpsUpgradeOf("http://localhost/page"));
        assertNull(UrlUtil.httpsUpgradeOf("http://example.test/page"));
    }
}
