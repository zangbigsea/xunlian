package io.github.xunlian.browser;

/**
 * 保存浏览器复核的文档状态、最终地址和页面快照，不覆盖原始 HTTP 结果。
 *
 * @author zanghaibin
 */
public record BrowserReview(
        int status,
        String finalUrl,
        String title,
        String html,
        boolean accessible,
        String detail,
        java.util.List<BrowserNetworkRequest> networkRequests,
        boolean networkIncomplete) {
    private static final java.util.regex.Pattern ERROR_TITLE = java.util.regex.Pattern.compile(
            "(?iu)^(?:(?:http\\s*(?:status\\s*)?|http\\s*状态\\s*)?(?:40[134]|410|429|5\\d{2})"
                    + "(?:\\s*[-–—:：]?\\s*(?:forbidden|not found|internal server error|bad gateway|service unavailable|gateway timeout|"
                    + "禁止访问|未找到|服务器内部错误|服务不可用|网关超时))?|service unavailable|服务不可用)$");

    public BrowserReview(
            int status,
            String finalUrl,
            String title,
            String html,
            boolean accessible,
            String detail) {
        this(status, finalUrl, title, html, accessible, detail, java.util.List.of(), false);
    }

    public BrowserReview {
        networkRequests = java.util.List.copyOf(networkRequests);
    }

    /** 创建浏览器不可用时的复核结果，并保留原因。 */
    public static BrowserReview unavailable(String detail) {
        return new BrowserReview(-1, null, null, null, false, detail);
    }

    /** 根据浏览器响应状态和页面内容判断是否能确认访问成功。 */
    public static boolean confirmsAccess(int status, String text, String html) {
        if (status < 200 || status >= 300 || text == null || text.isBlank()) return false;
        String content = text.toLowerCase(java.util.Locale.ROOT);
        return !content.contains("验证码")
                && !content.contains("captcha")
                && !content.contains("人机验证")
                && !content.contains("安全验证")
                && !content.contains("访问被拒绝")
                && !content.contains("access denied")
                && !content.contains("checking your browser");
    }

    static boolean hasErrorTitle(String title) {
        return title != null && ERROR_TITLE.matcher(title.strip()).matches();
    }
}
