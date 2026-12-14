package io.github.xunlian.storage;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.Properties;

/**
 * 管理本地 H2 数据库及历史快照表结构，事务保存配置并首次导入旧配置文件。
 *
 * @author zanghaibin
 */
public final class AppDatabase {
    private final Path path;
    private Path legacyPath;

    public AppDatabase(Path path) {
        this.path = path.toAbsolutePath().normalize();
    }

    public static AppDatabase defaultDatabase() {
        return defaultDatabase(Path.of(System.getProperty("user.dir"), "data"));
    }

    static AppDatabase defaultDatabase(Path directory) {
        AppDatabase database = new AppDatabase(directory.resolve("xunlian"));
        database.legacyPath = directory.resolve("linkchecker.mv.db").toAbsolutePath().normalize();
        return database;
    }

    /** 首次打开时迁移旧文件；新旧文件并存时以新库为准，不覆盖任何已有库。 */
    private static synchronized void migrateLegacyDatabase(Path legacy, Path target)
            throws IOException {
        if (legacy == null || Files.exists(target) || !Files.exists(legacy)) return;
        // 先确认旧库没有被其他程序占用；迁移失败时不创建空的新库。
        try (var channel = java.nio.channels.FileChannel.open(
                legacy, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            try (var lock = channel.tryLock()) {
                if (lock == null) throw new IOException("旧数据库正在使用，请关闭旧版巡链后重试");
            }
        } catch (java.nio.channels.OverlappingFileLockException ex) {
            throw new IOException("旧数据库正在使用，请关闭旧版巡链后重试", ex);
        }
        Files.move(legacy, target);
    }

    public Path path() {
        return path;
    }

    public Connection open() throws IOException {
        return DatabaseLifecycle.open(path, this::openConnection);
    }

    /** 等待正在使用的连接释放后，执行数据库的正常关闭。 */
    public void shutdown() throws IOException {
        DatabaseLifecycle.shutdown(path);
    }

    /** 每天首次启动备份已有数据库，保留最近七份成功的备份。 */
    public void backupDaily() throws IOException {
        Files.createDirectories(path.getParent());
        migrateLegacyDatabase(legacyPath, Path.of(path + ".mv.db"));
        if (!Files.exists(Path.of(path + ".mv.db"))) return;
        Path directory = path.getParent().resolve("backups");
        Files.createDirectories(directory);
        String prefix = path.getFileName() + "-";
        Path backup = directory.resolve(prefix + java.time.LocalDate.now() + ".zip");
        if (Files.exists(backup)) {
            try (Connection ignored = open()) {
                // 即使当天已有备份，也要在构建界面前检查数据库能否正常打开。
                return;
            } catch (SQLException ex) {
                throw new IOException("数据库检查失败", ex);
            }
        }
        Path temporary = Files.createTempFile(directory, prefix, ".tmp");
        try {
            try (Connection connection = open(); Statement statement = connection.createStatement()) {
                statement.execute("BACKUP TO '" + temporary.toString().replace("'", "''") + "'");
            }
            Files.move(temporary, backup);
            try (var files = Files.list(directory)) {
                var backups = files.filter(p -> p.getFileName().toString()
                                .matches(java.util.regex.Pattern.quote(prefix) + "\\d{4}-\\d{2}-\\d{2}\\.zip"))
                        .sorted(java.util.Comparator.reverseOrder()).toList();
                for (int i = 7; i < backups.size(); i++) Files.delete(backups.get(i));
            }
        } catch (SQLException ex) {
            throw new IOException("数据库备份失败", ex);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private Connection openConnection() throws IOException {
        try {
            Files.createDirectories(path.getParent());
            migrateLegacyDatabase(legacyPath, Path.of(path + ".mv.db"));
            Connection connection =
                    DriverManager.getConnection(
                            "jdbc:h2:file:"
                                    + path.toString().replace('\\', '/')
                                    + ";WRITE_DELAY=0",
                            "sa",
                            "");
            try (Statement statement = connection.createStatement()) {
                statement.execute(
                        "CREATE TABLE IF NOT EXISTS app_config (config_key VARCHAR(100) PRIMARY"
                                + " KEY, content CLOB NOT NULL)");
                statement.execute(
                        "CREATE TABLE IF NOT EXISTS scan_run (id VARCHAR(36) PRIMARY KEY, name CLOB"
                            + " NOT NULL, kind VARCHAR(30) NOT NULL, started BIGINT NOT NULL,"
                            + " finished BIGINT, state VARCHAR(40) NOT NULL, checked INT DEFAULT 0,"
                            + " broken INT DEFAULT 0, warn INT DEFAULT 0, summaries CLOB,"
                            + " schema_version INT DEFAULT 1 NOT NULL)");
                statement.execute("ALTER TABLE scan_run ADD COLUMN IF NOT EXISTS task_id VARCHAR(100)");
                statement.execute("ALTER TABLE scan_run ADD COLUMN IF NOT EXISTS sensitive_count INT");
                statement.execute("ALTER TABLE scan_run ADD COLUMN IF NOT EXISTS text_count INT");
                statement.execute(
                        "CREATE INDEX IF NOT EXISTS scan_run_started ON scan_run(started DESC,"
                                + " id)");
                statement.execute(
                        "CREATE TABLE IF NOT EXISTS scan_link (run_id VARCHAR(36) NOT NULL"
                            + " REFERENCES scan_run(id) ON DELETE CASCADE, ordinal INT NOT NULL,"
                            + " content CLOB NOT NULL, PRIMARY KEY(run_id, ordinal))");
                statement.execute("CREATE TABLE IF NOT EXISTS manual_review (rule_key VARCHAR(64) NOT NULL,"
                        + " run_id VARCHAR(36) NOT NULL, content CLOB NOT NULL, PRIMARY KEY(rule_key,run_id))");
                statement.execute("CREATE TABLE IF NOT EXISTS manual_review_event (id VARCHAR(36) PRIMARY KEY,"
                        + " rule_key VARCHAR(64) NOT NULL, run_id VARCHAR(36) NOT NULL, content CLOB NOT NULL)");
                statement.execute("CREATE TABLE IF NOT EXISTS scan_checkpoint (run_id VARCHAR(36) PRIMARY KEY"
                        + " REFERENCES scan_run(id) ON DELETE CASCADE, updated BIGINT NOT NULL, payload CLOB NOT NULL)");
                statement.execute("CREATE TABLE IF NOT EXISTS scan_checkpoint_link (run_id VARCHAR(36) NOT NULL"
                        + " REFERENCES scan_checkpoint(run_id) ON DELETE CASCADE, record_id VARCHAR(64) NOT NULL,"
                        + " site_index INT NOT NULL, record_key CLOB NOT NULL, excluded BOOLEAN NOT NULL,"
                        + " digest VARCHAR(64) NOT NULL, content CLOB NOT NULL, PRIMARY KEY(run_id,record_id))");
                        statement.execute(
                                "CREATE TABLE IF NOT EXISTS wcm_detect_word (profile VARCHAR(255) NOT NULL,"
                                        + " id VARCHAR(32) NOT NULL, word VARCHAR(255) NOT NULL, detect_type VARCHAR(16)"
                                        + " NOT NULL, error_type VARCHAR(1024) NOT NULL, suggestion VARCHAR(255) NOT NULL,"
                                        + " suggestion_desc VARCHAR(2000) NOT NULL, error_level VARCHAR(16) NOT NULL,"
                                        + " site_host VARCHAR(255) NOT NULL, ordinal INT NOT NULL, PRIMARY KEY(profile,id))");
                        statement.execute(
                        "CREATE INDEX IF NOT EXISTS wcm_detect_word_host ON wcm_detect_word(site_host)");
                        statement.execute(
                        "CREATE INDEX IF NOT EXISTS wcm_detect_word_order ON wcm_detect_word(profile, ordinal)");
                        } catch (SQLException error) {
                io.github.xunlian.util.AppLog.error("AppDatabase 操作异常", error);
                connection.close();
                throw error;
            }
            return connection;
        } catch (SQLException error) {
                io.github.xunlian.util.AppLog.error("AppDatabase 操作异常", error);
            throw new IOException("本地数据库访问失败：" + error.getMessage(), error);
        }
    }

    public String read(String key) throws IOException {
        try (Connection c = open();
                PreparedStatement query =
                        c.prepareStatement("SELECT content FROM app_config WHERE config_key=?")) {
            query.setString(1, key);
            try (ResultSet rs = query.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException error) {
                io.github.xunlian.util.AppLog.error("AppDatabase 操作异常", error);
            throw new IOException("读取数据库配置失败", error);
        }
    }

    public void write(String key, String content) throws IOException {
        try (Connection c = open();
                PreparedStatement query =
                        c.prepareStatement(
                                "MERGE INTO app_config (config_key,content) KEY(config_key) VALUES"
                                        + " (?,?)")) {
            query.setString(1, key);
            query.setString(2, content);
            query.executeUpdate();
        } catch (SQLException error) {
                io.github.xunlian.util.AppLog.error("AppDatabase 操作异常", error);
            throw new IOException("保存数据库配置失败", error);
        }
    }

    public Properties loadProperties(String key, Path legacy) throws IOException {
        String content = read(key);
        Properties properties = new Properties();
        if (content == null) {
            if (Files.exists(legacy)) {
                try (Reader reader = Files.newBufferedReader(legacy, StandardCharsets.UTF_8)) {
                    properties.load(reader);
                }
            }
            // 由调用方完成字段校验后提交迁移，损坏的旧文件不会成为数据库配置。
        } else {
            properties.load(new StringReader(content));
        }
        return properties;
    }

    public void importPropertiesIfMissing(String key, Properties properties) throws IOException {
        StringWriter writer = new StringWriter();
        properties.store(writer, "Imported Xunlian settings");
        try (Connection c = open()) {
            insertConfigIfMissing(c, key, writer.toString());
        } catch (SQLException error) {
            io.github.xunlian.util.AppLog.error("AppDatabase 操作异常", error);
            throw new IOException("迁移旧配置失败", error);
        }
    }

    static void insertConfigIfMissing(Connection connection, String key, String content) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "MERGE INTO app_config AS target"
                        + " USING (VALUES (CAST(? AS VARCHAR), CAST(? AS CLOB))) AS entry(config_key, content)"
                        + " ON target.config_key = entry.config_key"
                        + " WHEN NOT MATCHED THEN INSERT (config_key, content) VALUES (entry.config_key, entry.content)")) {
            query.setString(1, key);
            query.setString(2, content);
            query.executeUpdate();
        }
    }

    public void saveProperties(String key, Properties properties) throws IOException {
        StringWriter writer = new StringWriter();
        properties.store(writer, "Xunlian settings");
        write(key, writer.toString());
    }
}
