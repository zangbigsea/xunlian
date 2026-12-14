package io.github.xunlian.config;

import io.github.xunlian.util.UrlUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 保存链接检测的范围、请求策略和浏览器渲染参数。
 *
 * @author zanghaibin
 */
public class CrawlConfig {

    /** 内置默认排除规则：排除图片、JS/CSS/字体静态文件、音视频、压缩包安装包 */
    public static final String DEFAULT_EXCLUDES =
            String.join(
                    "\n",
                    "# 排除常见图片文件",
                    "regex:(?i)\\.(jpg|jpeg|png|gif|bmp|webp|svg|ico|cur)(\\?.*)?$",
                    "# 排除JS/CSS/字体等静态资源",
                    "regex:(?i)\\.(css|js|map|less|scss|woff|woff2|ttf|eot|otf)(\\?.*)?$",
                    "# 排除音视频与流媒体文件",
                    "regex:(?i)\\.(mp4|mp3|avi|mov|flv|wmv|wav|ogg|webm|m3u8|ts)(\\?.*)?$",
                    "# 排除压缩包与安装程序",
                    "regex:(?i)\\.(zip|rar|7z|tar|gz|bz2|exe|msi|apk|dmg|iso)(\\?.*)?$");

    /**
     * 定义动态页面的自动识别、全部渲染和关闭渲染模式。
     *
     * @author zanghaibin
     */
    public enum RenderMode {
        AUTO("自动识别(推荐)"),
        ALL("全部渲染(慢)"),
        OFF("关闭");

        public final String label;

        RenderMode(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /** 每行一个路径正则；渲染未关闭时，匹配页面强制交给浏览器。 */
    public String forceRenderPaths = "";

    /** 站内普通链接去重时忽略的查询参数名，每行一个，区分大小写。 */
    public String ignoredQueryParameters = "";

    public String settingsSource = "任务设置";

    public String startUrl;

    /** 本次入口未显式指定协议，允许在 SNI 拒绝时选择 HTTP。 */
    public boolean autoProtocol;

    public String ownerEmail = "";
    public List<String> startUrls = new ArrayList<>();

    /** 并发线程数（默认 4，避免触发政府/门户网站反爬封禁） */
    public int threads = 4;

    /** 最大爬取深度，0 表示不限制（起始页深度为 0，深度为 N 时只解析深度 &lt; N 的页面） */
    public int maxDepth = 0;

    /** 最多解析多少个站内页面，0 表示不限制 */
    public int maxPages = 50000;

    public int timeoutMs = 15000;

    /** 每个请求前的延迟（毫秒），默认 300ms 防止把对方网站压垮或触发 IP 封禁 */
    public int delayMs = 300;

    /** 是否检查站外链接（只检查是否可访问，不会继续爬取） */
    public boolean checkExternal = true;

    /** 是否检查图片/JS/CSS 等页面内嵌静态资源标签（默认关闭，配合排除规则跳过静态资源） */
    public boolean checkResources = false;

    /** 检测完整文本正文的身份证号和手机号特征。 */
    public boolean checkSensitiveContent = true;

    public TextDetectionConfig textDetection = new TextDetectionConfig();

    /** 子域名是否视为站内（如 news.example.com 属于 example.com） */
    public boolean includeSubdomains = false;

    /** 忽略 HTTPS 证书错误 */
    public boolean insecure = false;

    /** 排除规则：每行一条（# 开头为注释），URL 包含该文本即排除；以 regex: 开头表示正则 */
    public String excludes = DEFAULT_EXCLUDES;

    // ---------------- 浏览器渲染（处理 Vue/React 等动态页面和 JS 分页）

    public RenderMode renderMode = RenderMode.AUTO;

    /** 同时打开的 Firefox 142 数量 */
    public int browserCount = 1;

    /** 每个动态页面最多自动点击多少次“下一页” */
    public int maxPaginationClicks = 200;

    /** 渲染/翻页后等待内容稳定的最长时间（毫秒） */
    public int renderWaitMs = 8000;

    /** 显示浏览器窗口（调试用），默认无头模式 */
    public boolean showBrowser = false;

    /** 旧版 Chrome 路径，仅供历史数据兼容 */
    public String chromePath = ""; // 保留历史配置兼容，不再使用
    /** 独立 Firefox 142.0 路径，留空使用随程序部署的版本。 */
    public String firefoxPath = "";

    /** 旧版 ChromeDriver 路径，仅供历史数据兼容 */
    public String chromeDriverPath = ""; // 保留历史配置兼容，不再使用
    /** GeckoDriver 路径，留空使用随程序部署的版本。 */
    public String geckoDriverPath = "";

    /** 复制当前检测参数，并为指定站点设置入口地址。 */
    public CrawlConfig copyForSite(String siteUrl) {
        CrawlConfig c = new CrawlConfig();
        c.autoProtocol =
                !siteUrl.matches("(?i)^https?://.*")
                        || (this.autoProtocol && siteUrl.equals(this.startUrl));
        c.startUrl =
                UrlUtil.normalize(
                        siteUrl.matches("(?i)^https?://.*") ? siteUrl : "https://" + siteUrl);
        if (c.startUrl == null) throw new IllegalArgumentException("起始网址无效：" + siteUrl);
        c.settingsSource = this.settingsSource;
        c.forceRenderPaths = this.forceRenderPaths;
        c.ignoredQueryParameters = this.ignoredQueryParameters;
        c.ownerEmail = this.ownerEmail;
        c.threads = this.threads;
        c.maxDepth = this.maxDepth;
        c.maxPages = this.maxPages;
        c.timeoutMs = this.timeoutMs;
        c.delayMs = this.delayMs;
        c.checkExternal = this.checkExternal;
        c.checkResources = this.checkResources;
        c.checkSensitiveContent = this.checkSensitiveContent;
        c.textDetection = this.textDetection == null ? new TextDetectionConfig() : this.textDetection.copy();
        c.includeSubdomains = this.includeSubdomains;
        c.insecure = this.insecure;
        c.excludes = this.excludes;
        c.renderMode = this.renderMode;
        c.browserCount = this.browserCount;
        c.maxPaginationClicks = this.maxPaginationClicks;
        c.renderWaitMs = this.renderWaitMs;
        c.showBrowser = this.showBrowser;
        c.firefoxPath = this.firefoxPath;
        c.geckoDriverPath = this.geckoDriverPath;
        c.chromePath = this.chromePath;
        c.chromeDriverPath = this.chromeDriverPath;
        return c;
    }
}
