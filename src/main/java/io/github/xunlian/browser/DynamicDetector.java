package io.github.xunlian.browser;

import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/**
 * 判断一个静态 HTML 是否需要浏览器渲染： 页面中存在 Vue/Angular/React 等前端框架生成的链接或分页组件时，静态解析会漏掉链接。 注意：jsoup 会忽略 HTML
 * 注释，注释里的模板代码不会造成误判。
 *
 * @author zanghaibin
 */
public final class DynamicDetector {

    private DynamicDetector() {}

    /**
     * @return 需要渲染的原因；不需要时返回 null
     */
    public static String reason(Document doc) {
        for (Element e : doc.getAllElements()) {
            String tag = e.tagName().toLowerCase();
            if (tag.endsWith("-pagination")
                    || tag.equals("pagination")
                    || tag.equals("router-link")
                    || tag.equals("nuxt-link")) {
                return "前端组件 <" + tag + ">";
            }
            for (Attribute a : e.attributes()) {
                String k = a.getKey().toLowerCase();
                switch (k) {
                    case ":href":
                    case "v-bind:href":
                    case "ng-href":
                    case "[href]":
                    case "[routerlink]":
                    case "routerlink":
                    case ":to":
                        return "动态链接属性 " + k;
                    case "href":
                    case "src":
                        if (a.getValue().contains("{{")) {
                            return "模板链接 " + a.getValue();
                        }
                        break;
                    default:
                        break;
                }
            }
        }
        for (Element template : doc.select("script[type=text/html], script[type=text/x-template]")) {
            for (Element link : org.jsoup.Jsoup.parseBodyFragment(template.data()).select("a[href], area[href]")) {
                if (link.attr("href").contains("{{")) return "HTML 模板中的动态链接";
            }
        }
        for (Element element : doc.select("button, a, span")) {
            String text = element.text().replaceAll("\\s+", "");
            String href = element.attr("href").trim();
            boolean navigation =
                    !href.isEmpty()
                            && !href.equals("#")
                            && !href.toLowerCase(java.util.Locale.ROOT).startsWith("javascript:");
            boolean control =
                    element.tagName().equals("button")
                            || element.hasAttr("onclick")
                            || element.hasAttr("@click")
                            || element.className().contains("load-more")
                            || (element.parent() != null
                                    && element.parent().className().contains("load-more"));
            if (!navigation
                    && control
                    && text.matches("(?i)(加载更多|查看更多|loadmore|showmore)[>›»….]*")) {
                return "加载更多控件";
            }
        }
        int links = doc.select("a[href]").size();
        Element root = doc.selectFirst("#app, #root, #__next, #__nuxt, [ng-app], [data-reactroot]");
        if (root != null && root.text().trim().length() < 30 && links < 5) {
            return "空的前端挂载点";
        }
        if (doc.body() != null
                && doc.body().text().trim().length() < 50
                && links < 3
                && !doc.select("script").isEmpty()) {
            return "页面内容几乎为空（由脚本生成）";
        }
        return null;
    }
}
