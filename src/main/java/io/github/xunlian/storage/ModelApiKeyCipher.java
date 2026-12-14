package io.github.xunlian.storage;

import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Crypt32Util;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

/**
 * 使用当前 Windows 用户的 DPAPI 加密模型 API Key，避免配置和扫描快照保存明文凭据。
 *
 * @author zanghaibin
 */
public final class ModelApiKeyCipher {
    private static final String PREFIX = "dpapi:model:v1:";
    private ModelApiKeyCipher() {}
    public static String encrypt(String key) throws IOException {
        byte[] bytes = key.getBytes(StandardCharsets.UTF_8);
        try {
            if (!Platform.isWindows()) throw new IOException("API Key 加密保存需要 Windows 环境");
            return PREFIX + Base64.getEncoder().encodeToString(Crypt32Util.cryptProtectData(bytes));
        } catch (RuntimeException | LinkageError ex) { throw new IOException("无法加密 API Key，请检查当前 Windows 用户环境"); }
        finally { Arrays.fill(bytes, (byte) 0); }
    }
    public static String decrypt(String encrypted) throws IOException {
        byte[] bytes = null;
        try {
            if (!Platform.isWindows() || !encrypted.startsWith(PREFIX)) throw new IOException("API Key 密文无效，请重新填写并保存");
            bytes = Crypt32Util.cryptUnprotectData(Base64.getDecoder().decode(encrypted.substring(PREFIX.length())));
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (RuntimeException | LinkageError ex) { throw new IOException("无法解密 API Key，请在原 Windows 用户下运行或重新填写"); }
        finally { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
    }
}
