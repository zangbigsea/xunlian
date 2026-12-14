package io.github.xunlian.crawler;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.Set;

/**
 * 验证 CSS 引用解析覆盖相对路径、导入、转义和无效资源过滤。
 *
 * @author zanghaibin
 */
public class CssLinkExtractorTest {
    @Test
    public void extractsUrlsAndBothImportFormsRelativeToStylesheet() {
        String css =
                "@import 'nested.css'; @import url(\"other.css\"); a {background:"
                        + " url('../images/broken.png')} b {src: URL(//cdn.test/font.woff2)}";
        assertEquals(
                Set.of(
                        "https://example.test/css/nested.css",
                        "https://example.test/css/other.css",
                        "https://example.test/images/broken.png",
                        "https://cdn.test/font.woff2"),
                CssLinkExtractor.extract(css, "https://example.test/css/main.css"));
    }

    @Test
    public void ignoresCommentsStringsEmbeddedDataAndFragments() {
        String css =
                "/*url(wrong.png) @import 'wrong.css';*/ a{content:\"url(fake.png)\";"
                        + "background:url(data:image/png;base64,abc);filter:url(#mask);src:url()}";
        assertTrue(CssLinkExtractor.extract(css, "https://example.test/main.css").isEmpty());
    }

    @Test
    public void decodesCssEscapesAndDeduplicatesReferences() {
        String css =
                "a{background:url(\"../im\\61 ges/a\\ b.png\")} b{background:url('../images/a"
                        + " b.png')}";
        assertEquals(
                Set.of("https://example.test/images/a%20b.png"),
                CssLinkExtractor.extract(css, "https://example.test/css/main.css"));
    }

    @Test
    public void skipsUncompiledVariablesFromPublishedIconStylesheet() {
        String css =
                "@font-face{src:url($font-path/iconfont.eot?t=1583831259990);"
                        + "src:url($font-path/iconfont.eot?t=1583831259990#iefix),"
                        + "url($font-path/iconfont.woff?t=1583831259990),"
                        + "url($font-path/iconfont.ttf?t=1583831259990),"
                        + "url($font-path/iconfont.svg?t=1583831259990#iconfont);}";
        assertTrue(
                CssLinkExtractor.extract(
                                css, "http://www.example.com/resources/bin-ui/styles/icon.css")
                        .isEmpty());
    }

    @Test
    public void skipsInterpolationAndVariableFunctionsWithoutDroppingRealUrls() {
        String css =
                "@import '$theme/main.css';"
                        + "a{background:url(#{asset}/a.png)} b{background:url(@{assets}/b.png)}"
                        + "c{background:url(${assets}/c.png)} d{background:url(var(--background))}"
                        + "e{background:url('/fonts/iconfont.woff?t=1583831259990')}"
                        + "f{background:url('/images/price$tag.png?currency=$usd')}"
                        + "g{background:url('/fonts/%24literal/font.woff')}";
        assertEquals(
                Set.of(
                        "https://example.test/fonts/iconfont.woff?t=1583831259990",
                        "https://example.test/images/price$tag.png?currency=$usd",
                        "https://example.test/fonts/%24literal/font.woff"),
                CssLinkExtractor.extract(css, "https://example.test/css/main.css"));
    }
}
