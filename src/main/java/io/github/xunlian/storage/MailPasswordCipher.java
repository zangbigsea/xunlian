package io.github.xunlian.storage;

import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Crypt32Util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

/**
 * 使用 Windows 当前用户的 DPAPI 加密 SMTP 凭据，应用不保存解密密钥。
 *
 * @author zanghaibin
 */
public final class MailPasswordCipher {
    private static final String PREFIX = "dpapi:v1:";

    private MailPasswordCipher() {}

    public static String encrypt(String password) throws IOException {
        requireWindows();
        byte[] plain = password.getBytes(StandardCharsets.UTF_8);
        try {
            return PREFIX + Base64.getEncoder().encodeToString(Crypt32Util.cryptProtectData(plain));
        } catch (RuntimeException | LinkageError ex) {
            throw new IOException("无法加密邮件授权码，请检查当前 Windows 用户环境", ex);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    public static String decrypt(String encrypted) throws IOException {
        requireWindows();
        if (!encrypted.startsWith(PREFIX)) throw new IOException("邮件授权码密文格式无效，请重新填写并保存");
        byte[] plain = null;
        try {
            plain =
                    Crypt32Util.cryptUnprotectData(
                            Base64.getDecoder().decode(encrypted.substring(PREFIX.length())));
            return new String(plain, StandardCharsets.UTF_8);
        } catch (RuntimeException | LinkageError ex) {
            throw new IOException("无法解密邮件授权码，请在原 Windows 用户下运行，或重新填写并保存", ex);
        } finally {
            if (plain != null) Arrays.fill(plain, (byte) 0);
        }
    }

    private static void requireWindows() throws IOException {
        if (!Platform.isWindows())
            throw new IOException("本地凭据加密目前支持 Windows；其他系统请使用 XUNLIAN_SMTP_PASSWORD 环境变量（兼容 LINKCHECKER_SMTP_PASSWORD）");
    }
}
