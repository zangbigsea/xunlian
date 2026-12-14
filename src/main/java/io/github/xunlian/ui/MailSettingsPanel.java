package io.github.xunlian.ui;

import io.github.xunlian.storage.MailSettingsStore;

import java.awt.*;

import javax.swing.*;

/**
 * 编辑 SMTP 发信设置，展示凭据加密保存方式并支持解密失败后的重新录入。
 *
 * @author zanghaibin
 */
public final class MailSettingsPanel {
    private MailSettingsPanel() {}

    public static void show(Component parent) {
        try {
            var store = MailSettingsStore.defaultStore();
            MailSettingsStore.Settings settings;
            try {
                settings = store.load();
            } catch (java.io.IOException ex) {
                io.github.xunlian.util.AppLog.error("MailSettingsPanel 操作异常", ex);
                settings = store.loadWithoutPassword();
                JOptionPane.showMessageDialog(parent, ex.getMessage() + "\n请重新填写授权码后保存。");
            }
            JTextField host = new JTextField(settings.host(), 28);
            JSpinner port = new JSpinner(new SpinnerNumberModel(settings.port(), 1, 65535, 1));
            JComboBox<String> encryption =
                    new JComboBox<>(new String[] {"SSL / TLS（通常为 465）", "STARTTLS（通常为 587）"});
            encryption.setSelectedIndex(settings.ssl() ? 0 : 1);
            JTextField username = new JTextField(settings.username());
            JPasswordField password = new JPasswordField(settings.password());
            JTextField from = new JTextField(settings.from());
            JPanel fields = new JPanel(new GridLayout(0, 2, 12, 10));
            fields.add(new JLabel("SMTP 服务器"));
            fields.add(host);
            fields.add(new JLabel("端口"));
            fields.add(port);
            fields.add(new JLabel("传输加密"));
            fields.add(encryption);
            fields.add(new JLabel("登录账号（无认证可留空）"));
            fields.add(username);
            fields.add(new JLabel("授权码 / 密码"));
            fields.add(password);
            fields.add(new JLabel("发件人邮箱"));
            fields.add(from);
            JPanel content = new JPanel(new BorderLayout(0, 12));
            content.add(fields, BorderLayout.CENTER);
            content.add(
                    new JLabel(
                            "<html>授权码使用 Windows 当前用户加密保存，重启后自动读取。<br>更换电脑或 Windows"
                                    + " 用户后，请重新填写授权码。<br>收件人取自网址库的负责人邮箱，同一负责人每次任务只发送一封。</html>"),
                    BorderLayout.SOUTH);
            while (JOptionPane.showConfirmDialog(
                            parent,
                            content,
                            "邮件设置",
                            JOptionPane.OK_CANCEL_OPTION,
                            JOptionPane.PLAIN_MESSAGE)
                    == JOptionPane.OK_OPTION) {
                try {
                    store.save(
                            new MailSettingsStore.Settings(
                                    host.getText().trim(),
                                    (Integer) port.getValue(),
                                    encryption.getSelectedIndex() == 0,
                                    username.getText().trim(),
                                    new String(password.getPassword()),
                                    from.getText().trim()));
                    return;
                } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("MailSettingsPanel 操作异常", ex);
                    JOptionPane.showMessageDialog(parent, "保存邮件设置失败：" + ex.getMessage());
                }
            }
        } catch (Exception ex) {
                io.github.xunlian.util.AppLog.error("MailSettingsPanel 操作异常", ex);
            JOptionPane.showMessageDialog(parent, "读取邮件设置失败：" + ex.getMessage());
        }
    }
}
