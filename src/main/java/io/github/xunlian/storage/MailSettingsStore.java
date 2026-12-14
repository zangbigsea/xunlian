package io.github.xunlian.storage;

import jakarta.mail.internet.InternetAddress;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Properties;

/**
 * 保存 SMTP 配置与当前 Windows 用户加密的凭据，支持重启后恢复授权码。
 *
 * @author zanghaibin
 */
public final class MailSettingsStore {
    private final Path file;
    private AppDatabase database;

    public MailSettingsStore(Path file) {
        this.file = file.toAbsolutePath();
    }

    public MailSettingsStore(Path legacyFile, AppDatabase database) {
        this(legacyFile);
        this.database = database;
    }

    public static MailSettingsStore defaultStore() {
        MailSettingsStore store =
                new MailSettingsStore(Path.of(System.getProperty("user.dir"), "mail.properties"));
        store.database = AppDatabase.defaultDatabase();
        return store;
    }

    /**
     * 描述一次发送所使用的服务器、加密方式及发件人身份。
     *
     * @author zanghaibin
     */
    public record Settings(
            String host, int port, boolean ssl, String username, String password, String from) {
        public void validate() {
            if (host == null || host.isBlank() || host.matches(".*[\\s/\\r\\n].*"))
                throw new IllegalArgumentException("请填写有效的 SMTP 服务器地址");
            if (port < 1 || port > 65535) throw new IllegalArgumentException("SMTP 端口应为 1～65535");
            address(from);
            if (!username.isBlank() && password.isBlank())
                throw new IllegalArgumentException("请填写 SMTP 授权码 / 密码");
        }

        @Override
        public String toString() {
            return "SMTP " + host + ":" + port;
        }
    }

    public static String address(String value) {
        try {
            if (value == null || value.isBlank() || value.contains("\r") || value.contains("\n"))
                throw new IllegalArgumentException();
            InternetAddress[] parsed = InternetAddress.parse(value.trim(), true);
            if (parsed.length != 1 || parsed[0].isGroup()) throw new IllegalArgumentException();
            parsed[0].validate();
            if (!parsed[0].getAddress().contains("@")) throw new IllegalArgumentException();
            return parsed[0].getAddress();
        } catch (Exception ex) {
            throw new IllegalArgumentException("邮箱地址无效：" + value);
        }
    }

    /** 新名称的非空环境变量优先，旧变量保留兼容。 */
    static String environmentPassword(java.util.Map<String, String> environment) {
        String password = environment.getOrDefault("XUNLIAN_SMTP_PASSWORD", "");
        return password.isEmpty()
                ? environment.getOrDefault("LINKCHECKER_SMTP_PASSWORD", "")
                : password;
    }

    public Settings load() throws IOException {
        return load(true);
    }

    /** 密文损坏或更换系统用户时，仍可编辑服务器配置并重新填写授权码。 */
    public Settings loadWithoutPassword() throws IOException {
        return load(false);
    }

    private Settings load(boolean includePassword) throws IOException {
        Properties p = database == null ? new Properties() : database.loadProperties("mail", file);
        if (database == null && Files.exists(file))
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                p.load(reader);
            }
        String secret = "";
        if (includePassword) {
            secret = environmentPassword(System.getenv());
            if (secret.isEmpty() && !p.getProperty("password.encrypted", "").isEmpty())
                secret = MailPasswordCipher.decrypt(p.getProperty("password.encrypted"));
        }
        try {
            Settings settings =
                    new Settings(
                            p.getProperty("host", ""),
                            Integer.parseInt(p.getProperty("port", "465")),
                            Boolean.parseBoolean(p.getProperty("ssl", "true")),
                            p.getProperty("username", ""),
                            secret,
                            p.getProperty("from", ""));
            if (database != null) database.importPropertiesIfMissing("mail", p);
            return settings;
        } catch (RuntimeException ex) {
            throw new IOException("邮件配置无效，请重新保存邮件设置", ex);
        }
    }

    public void save(Settings settings) throws IOException {
        settings.validate();
        Properties p = new Properties();
        p.setProperty("host", settings.host());
        p.setProperty("port", String.valueOf(settings.port()));
        p.setProperty("ssl", String.valueOf(settings.ssl()));
        p.setProperty("username", settings.username());
        p.setProperty("from", settings.from());
        if (!settings.password().isEmpty()
                && (com.sun.jna.Platform.isWindows()
                        || !settings.password().equals(environmentPassword(System.getenv()))))
            p.setProperty("password.encrypted", MailPasswordCipher.encrypt(settings.password()));
        if (database != null) {
            database.saveProperties("mail", p);
            return;
        }
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "mail-", ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                p.store(
                        writer,
                        "SMTP settings; password protected with Windows current-user DPAPI");
            }
            try {
                Files.move(
                        temp,
                        file,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
