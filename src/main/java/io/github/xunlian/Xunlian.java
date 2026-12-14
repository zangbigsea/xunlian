package io.github.xunlian;

import io.github.xunlian.storage.AppDatabase;
import io.github.xunlian.ui.MainFrame;
import io.github.xunlian.ui.UiTheme;
import io.github.xunlian.util.AppLog;

import java.util.logging.Level;
import java.util.logging.Logger;

import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;

/**
 * 初始化桌面主题并在事件线程中启动巡链网站链接巡检工具。
 *
 * @author zanghaibin
 */
public class Xunlian {

    /**
     * 显示使用须知，用户同意后启动桌面界面。
     */
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            UiTheme.install();
            if (showUsageAgreement()) {
                new Thread(() -> launch(args), "xunlian-startup").start();
            }
        });
    }

    private static boolean showUsageAgreement() {
        JTextArea description = new JTextArea("""
                工具用途
                巡链用于网站日常巡检，可发现失效链接、访问异常，并根据配置检查网页中的疑似错字和敏感词。

                授权范围
                仅检测您拥有检测权限或已获得明确授权的网站。请按授权约定设置域名、页面范围和请求频率。遇到登录、验证码或其他访问限制时，请遵守网站的访问规则。站外链接也应纳入授权范围后再检测。

                结果与复核
                自动检测结果仅供参考，可能出现误报或漏报。网络波动、访问权限、页面动态加载和检测设置都会影响结果。
                复核链接异常时，请在浏览器中打开引用页面和目标链接，核对实际访问状态。复核错敏词时，请查看原文位置和上下文。确认后再安排修复或对外通报。

                报告与证据
                报告可能包含站点内部地址、页面内容片段及检测证据。请妥善保管，仅向有权查看的人员分享。
                """, 18, 44);
        description.setEditable(false);
        description.setLineWrap(true);
        description.setWrapStyleWord(true);
        description.setCaretPosition(0);
        String[] options = {"我同意", "退出"};
        int answer = JOptionPane.showOptionDialog(null,
                new Object[] {"请阅读并同意以下使用须知后继续。", new JScrollPane(description)},
                "巡链 · 使用须知", JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE,
                null, options, options[1]);
        return answer == 0;
    }

    private static void launch(String[] args) {
        AppLog.initialize();
        try {
            AppDatabase.defaultDatabase().backupDaily();
        } catch (java.io.IOException ex) {
            AppLog.error("启动前数据库备份失败", ex);
            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(null,
                    "数据库检查或备份失败，已停止启动并保留原数据：" + ex.getMessage(),
                    "无法安全启动", JOptionPane.ERROR_MESSAGE));
            return;
        }
        // 屏蔽 Selenium CDP 版本不匹配的无关警告日志
        Logger.getLogger("org.openqa.selenium").setLevel(Level.SEVERE);
        // 由当前 JDK 协商 TLS 版本，保留 TLS 1.3 等默认协议支持。
        SwingUtilities.invokeLater(
                () -> {
                    MainFrame f = new MainFrame();
                    if (args.length > 0) {
                        f.setStartUrl(args[0]);
                    }
                    f.setVisible(true);
                });
    }
}
