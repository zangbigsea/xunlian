package io.github.xunlian.storage;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * 保存网站名称、地址及负责人邮箱，并提供网址库文件的读写能力。
 *
 * @author zanghaibin
 */
public class SiteEntry {

    public String name;
    public String url;
    public String ownerEmail;

    public SiteEntry() {
        this("", "");
    }

    public SiteEntry(String url, String ownerEmail) {
        this(url, ownerEmail, "");
    }

    public SiteEntry(String url, String ownerEmail, String name) {
        this.name = name == null ? "" : name.trim();
        this.url = url == null ? "" : url.trim();
        this.ownerEmail = ownerEmail == null ? "" : ownerEmail.trim();
    }

    /** 旧版网址库路径，仅供首次迁移；CSV 导入导出接口继续保留。 */
    public static File defaultFile() {
        return new File(System.getProperty("user.dir"), "sites.csv");
    }

    /** 从 UTF-8 CSV 文件读取网站地址及负责人邮箱。 */
    public static List<SiteEntry> load(File file) throws IOException {
        List<SiteEntry> list = new ArrayList<>();
        if (file == null || !file.isFile()) {
            return list;
        }
        List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        boolean first = true;
        int urlColumn = 0, emailColumn = 1, nameColumn = -1;
        for (String line : lines) {
            line = line.replace("\uFEFF", "").trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            List<String> cols = parseCsvLine(line);
            if (first && cols.stream().anyMatch(c -> c.equals("网站地址") || c.equalsIgnoreCase("url"))) {
                for (int i = 0; i < cols.size(); i++) {
                    String header = cols.get(i).trim();
                    if (header.equals("网站地址") || header.equalsIgnoreCase("url")) urlColumn = i;
                    if (header.equals("负责人邮箱") || header.equalsIgnoreCase("ownerEmail")) emailColumn = i;
                    if (header.equals("网站名称") || header.equalsIgnoreCase("name")) nameColumn = i;
                }
                first = false;
                continue;
            }
            if (first && cols.size() >= 3) { nameColumn = 1; emailColumn = 2; }
            first = false;
            String u = cell(cols, urlColumn);
            String email = cell(cols, emailColumn);
            String name = cell(cols, nameColumn);
            if (!u.isEmpty() || !email.isEmpty() || !name.isEmpty()) {
                list.add(new SiteEntry(u, email, name));
            }
        }
        return list;
    }

    /** 将网址库写入带 BOM 的 UTF-8 CSV 文件。 */
    public static void save(File file, List<SiteEntry> entries) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (Writer w =
                new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            w.write('\uFEFF');
            w.write("网站地址,网站名称,负责人邮箱\r\n");
            for (SiteEntry e : entries) {
                String u = e.url == null ? "" : e.url.trim();
                String em = e.ownerEmail == null ? "" : e.ownerEmail.trim();
                if (u.isEmpty() && em.isEmpty() && (e.name == null || e.name.isBlank())) {
                    continue;
                }
                w.write(csvCell(u) + "," + csvCell(e.name) + "," + csvCell(em) + "\r\n");
            }
        }
    }

    /** 首次读取时导入旧网址库，以后以数据库为准。 */
    public static List<SiteEntry> loadDefault() throws IOException {
        return loadDatabase(AppDatabase.defaultDatabase(), defaultFile());
    }

    static List<SiteEntry> loadDatabase(AppDatabase database, File legacy) throws IOException {
        String content = database.read("sites");
        if (content == null) {
            List<SiteEntry> entries = load(legacy);
            saveDatabase(database, entries);
            return entries;
        }
        SiteEntry[] entries = new com.google.gson.Gson().fromJson(content, SiteEntry[].class);
        return new ArrayList<>(java.util.Arrays.asList(entries));
    }

    public static void saveDefault(List<SiteEntry> entries) throws IOException {
        saveDatabase(AppDatabase.defaultDatabase(), entries);
    }

    static void saveDatabase(AppDatabase database, List<SiteEntry> entries) throws IOException {
        database.write("sites", new com.google.gson.Gson().toJson(entries));
    }

    private static String cell(List<String> columns, int index) {
        return index >= 0 && index < columns.size() ? columns.get(index).trim() : "";
    }

    private static String csvCell(String s) {
        if (s == null) {
            return "";
        }
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    private static List<String> parseCsvLine(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (inQuotes && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cur.append('"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
            } else if ((c == ',' || c == '\t') && !inQuotes) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString());
        return out;
    }
}
