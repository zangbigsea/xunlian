package io.github.xunlian.storage;

import static org.junit.Assert.*;

import com.sun.jna.Platform;

import org.junit.*;
import org.junit.rules.TemporaryFolder;

import java.nio.file.*;

/**
 * 验证 Windows 用户级凭据加密、随机密文、篡改检测及密文损坏后的配置恢复。
 *
 * @author zanghaibin
 */
public class MailPasswordCipherTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));

    @Before
    public void windowsOnly() {
        Assume.assumeTrue(Platform.isWindows());
    }

    @Test
    public void roundTripsUnicodeWithDifferentCiphertexts() throws Exception {
        String secret = "测试授权码-123!";
        String first = MailPasswordCipher.encrypt(secret),
                second = MailPasswordCipher.encrypt(secret);
        assertNotEquals(first, second);
        assertFalse(first.contains(secret));
        assertEquals(secret, MailPasswordCipher.decrypt(first));
    }

    @Test
    public void rejectsModifiedAndUnknownCiphertexts() throws Exception {
        String encrypted = MailPasswordCipher.encrypt("dummy-secret");
        byte[] bytes =
                java.util.Base64.getDecoder().decode(encrypted.substring("dpapi:v1:".length()));
        bytes[bytes.length - 1] ^= 1;
        for (String invalid :
                new String[] {
                    "plain:secret",
                    "dpapi:v1:not-base64",
                    "dpapi:v1:" + java.util.Base64.getEncoder().encodeToString(bytes)
                }) {
            try {
                MailPasswordCipher.decrypt(invalid);
                fail("不应接受损坏的密文");
            } catch (java.io.IOException expected) {
            }
        }
    }

    @Test
    public void damagedSecretStillAllowsEditingAndReplacingSettings() throws Exception {
        Path file = folder.getRoot().toPath().resolve("mail.properties");
        Files.writeString(
                file,
                "host=smtp.example.test\n"
                        + "port=465\n"
                        + "from=sender@example.test\n"
                        + "password.encrypted=broken\n");
        var store = new MailSettingsStore(file);
        assertEquals("smtp.example.test", store.loadWithoutPassword().host());
        assertEquals("", store.loadWithoutPassword().password());
        store.save(
                new MailSettingsStore.Settings(
                        "smtp.example.test",
                        465,
                        true,
                        "sender@example.test",
                        "replacement",
                        "sender@example.test"));
        assertEquals("replacement", new MailSettingsStore(file).load().password());
        assertFalse(Files.readString(file).contains("replacement"));
    }

    @Test
    public void failedValidationDoesNotReplacePreviousCredentials() throws Exception {
        Path file = folder.getRoot().toPath().resolve("mail.properties");
        var store = new MailSettingsStore(file);
        store.save(
                new MailSettingsStore.Settings(
                        "smtp.example.test",
                        465,
                        true,
                        "sender@example.test",
                        "old-secret",
                        "sender@example.test"));
        try {
            store.save(
                    new MailSettingsStore.Settings(
                            "",
                            465,
                            true,
                            "sender@example.test",
                            "new-secret",
                            "sender@example.test"));
            fail("应拒绝无效配置");
        } catch (IllegalArgumentException expected) {
        }
        assertEquals("old-secret", new MailSettingsStore(file).load().password());
    }
}
