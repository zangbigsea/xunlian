package io.github.xunlian.browser;

import static org.junit.Assert.*;

import org.jsoup.Jsoup;
import org.junit.Test;

/**
 * 验证自动渲染识别加载更多，同时排除普通导航和末页文字。
 *
 * @author zanghaibin
 */
public class DynamicDetectorTest {
    @Test
    public void recognizesLoadMoreWithoutVueOrEmptyMountPoint() {
        assertEquals(
                "加载更多控件", DynamicDetector.reason(Jsoup.parse("<button>加载更多 &gt;&gt;</button>")));
        assertEquals(
                "加载更多控件",
                DynamicDetector.reason(
                        Jsoup.parse(
                                "<div class='load-more'><span onclick='load()'>Load"
                                        + " more</span></div>")));
    }

    @Test
    public void doesNotRenderPlainNavigationLinks() {
        assertNull(DynamicDetector.reason(Jsoup.parse("<a href='/news'>查看更多</a>")));
    }

    @Test
    public void recognizesLayuiArticleLinksInInertHtmlTemplates() {
        assertEquals("HTML 模板中的动态链接", DynamicDetector.reason(Jsoup.parse("""
                <nav><a href="/">首页</a><a href="/news">新闻</a></nav>
                <div id="news-container"></div>
                <script type="text/html">
                  <article><a href="{{= news.url}}">{{= news.title}}</a></article>
                </script>
                """)));
        assertNull(DynamicDetector.reason(Jsoup.parse("""
                <nav><a href="/">首页</a><a href="/news">新闻</a><a href="/help">帮助</a></nav>
                <script type="text/html"><p>{{= message}}</p><a href="/help">帮助</a></script>
                """)));
    }

    @Test
    public void doesNotRenderEndOfListLabel() {
        assertNull(
                DynamicDetector.reason(
                        Jsoup.parse("<div class='load-more'><span>没有更多...</span></div>")));
    }
}
