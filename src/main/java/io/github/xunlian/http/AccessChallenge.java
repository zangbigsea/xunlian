package io.github.xunlian.http;

import java.util.Locale;

/**
 * 根据错误响应正文中的验证证据识别访问限制，不把普通服务器错误一律视为反爬。
 *
 * @author zanghaibin
 */
public final class AccessChallenge {
    private AccessChallenge() {}

    /** 响应正文可以为空，EdgeOne 567 由状态码和服务端标识共同确认。 */
    public static String detect(int status, String body, String server) {
        if (status == 567 && server != null && "TencentEdgeOne".equalsIgnoreCase(server.trim())) {
            return "腾讯云 EdgeOne 拒绝了扫描请求";
        }
        return detect(status, body);
    }

    /** 根据状态码和响应内容识别常见访问验证提示。 */
    public static String detect(int status, String body) {
        if (status < 400 || body == null) return null;
        String text = body.toLowerCase(Locale.ROOT);
        if (text.contains("document.cookie")
                && (text.contains("location.href")
                        || text.contains("location.reload")
                        || text.contains("location.replace"))) {
            return "返回 Cookie / JavaScript 验证页";
        }
        if (text.contains("__jsl_clearance")
                || text.contains("wzwsconfirm")
                || text.contains("window['$_ts']")
                || text.contains("window[\"$_ts\"]")
                || text.contains("checking your browser")
                || text.contains("人机验证")
                || text.contains("安全验证")) return "返回浏览器安全验证页";
        return null;
    }
}
