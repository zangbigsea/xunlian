package io.github.xunlian.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.regex.*;
import org.jsoup.parser.Parser;

/**
 * 检测完整文本中的大陆身份证号及手机号特征，仅保存脱敏证据，合并重复页面快照。
 *
 * @author zanghaibin
 */
public final class ContentScan {
    // 完整 ASCII 标识符边界，避免从 UUID、哈希及业务编码中截取号码；中文紧邻号码仍可识别。
    private static final Pattern ID = Pattern.compile("(?<![A-Za-z0-9_])[1-9][0-9]{16}[0-9Xx](?![A-Za-z0-9_])");
    private static final Pattern PHONE = Pattern.compile("(?<![A-Za-z0-9_])(?:\\+?86[- ]?)?(1[3-9][0-9]{9})(?![A-Za-z0-9_])");
    private static final Pattern ESCAPE = Pattern.compile("\\\\u([0-9a-fA-F]{4})|\\\\x([0-9a-fA-F]{2})");
    private static final Set<String> PROVINCES = Set.of(
            "11", "12", "13", "14", "15", "21", "22", "23", "31", "32", "33", "34",
            "35", "36", "37", "41", "42", "43", "44", "45", "46", "50", "51", "52",
            "53", "54", "61", "62", "63", "64", "65");
    private static volatile String SALT = UUID.randomUUID().toString();
    private static final int LIMIT = 100;
    // 历史 Gson 省略 private 字段；仅持久化随机盐指纹和脱敏证据。
    final Map<String, String> identities = new LinkedHashMap<>();
    final Map<String, String> phones = new LinkedHashMap<>();
    public boolean checked;
    public boolean partial;
    public String unavailableReason;

    /** 断点内部保存指纹盐，恢复后才能合并同一号码的脱敏证据。 */
    public static String checkpointSalt() { return SALT; }
    public static void restoreCheckpointSalt(String salt) {
        if (salt == null || salt.isBlank()) throw new IllegalArgumentException("断点指纹盐无效");
        SALT = salt;
    }

    /** 检查源码、隐藏属性、注释及脚本，额外解析 HTML 实体和 Unicode/十六进制转义。 */
    public synchronized void inspect(String source, String stage) {
        if (source == null) return;
        checked = true;
        if (source.length() > 5 * 1024 * 1024) { source = source.substring(0, 5 * 1024 * 1024); partial = true; }
        String text = decode(source);
        Matcher ids = ID.matcher(text);
        while (ids.find()) {
            String number = ids.group().toUpperCase(Locale.ROOT);
            if (!hasAddressStructure(number) || !hasBirthday(number)) continue;
            if (!checksum(number)) continue;
            String type = "18位身份证号特征（日期、地址码结构及校验码通过）";
            add(identities, number, type + "：" + mask(number) + "；来源=" + stage);
            if (identities.size() >= LIMIT) { partial = true; break; }
        }
        Matcher mobiles = PHONE.matcher(text);
        while (mobiles.find()) {
            String number = mobiles.group(1);
            add(phones, number, "手机号特征：" + mask(number) + "；来源=" + stage);
            if (phones.size() >= LIMIT) { partial = true; break; }
        }
    }

    private void add(Map<String, String> target, String value, String evidence) {
        try {
            String key = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((SALT + value).getBytes(StandardCharsets.UTF_8)));
            if (target.size() < LIMIT) target.putIfAbsent(key, evidence);
            else if (!target.containsKey(key)) partial = true;
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    public synchronized void merge(ContentScan other) {
        if (other == null) return;
        checked |= other.checked;
        partial |= other.partial;
        if (other.unavailableReason != null) unavailableReason = other.unavailableReason;
        mergeMap(identities, other.identities);
        mergeMap(phones, other.phones);
    }

    private void mergeMap(Map<String, String> target, Map<String, String> source) {
        for (var entry : source.entrySet()) {
            if (target.containsKey(entry.getKey())) continue;
            if (target.size() >= LIMIT) { partial = true; break; }
            target.put(entry.getKey(), entry.getValue());
        }
    }

    public synchronized boolean hasFindings() { return !identities.isEmpty() || !phones.isEmpty(); }

    /**
     * 提供单条敏感信息的类型及脱敏证据，不暴露原始号码或内部指纹。
     *
     * @author zanghaibin
     */
    public record Finding(String type, String evidence) {}

    public synchronized List<Finding> findings() {
        List<Finding> findings = new ArrayList<>();
        identities.values().forEach(value -> findings.add(new Finding("身份证号", value)));
        phones.values().forEach(value -> findings.add(new Finding("手机号", value)));
        return List.copyOf(findings);
    }

    public synchronized int findingCount() { return identities.size() + phones.size(); }
    public synchronized String summary() {
        if (!checked) return "未检测（" + (unavailableReason == null ? "未获取文本正文或旧版历史" : unavailableReason) + "）";
        return (hasFindings() ? "疑似敏感内容：身份证号 " + identities.size() + " 个，手机号 " + phones.size() + " 个" :
                "已检测，未发现身份证号/手机号特征") + (partial ? "；检测不完整或命中达到保存上限" : "");
    }
    public synchronized String details() {
        List<String> values = new ArrayList<>(identities.values());
        values.addAll(phones.values());
        return summary() + (values.isEmpty() ? "" : "\n" + String.join("\n", values));
    }

    private static String mask(String number) {
        return number.length() == 11 ? number.substring(0, 3) + "****" + number.substring(7) :
                number.substring(0, 3) + "*".repeat(number.length() - 7) + number.substring(number.length() - 4);
    }

    /** 仅检查省级代码及市县段的基本结构，避免将省级业务流水号当作身份证。 */
    private static boolean hasAddressStructure(String number) {
        return PROVINCES.contains(number.substring(0, 2))
                && !number.substring(2, 4).equals("00")
                && !number.substring(4, 6).equals("00");
    }

    private static boolean hasBirthday(String number) {
        try {
            String date = number.substring(6, 14);
            LocalDate birthday = LocalDate.of(Integer.parseInt(date.substring(0, 4)),
                    Integer.parseInt(date.substring(4, 6)), Integer.parseInt(date.substring(6, 8)));
            return birthday.getYear() >= 1800 && !birthday.isAfter(LocalDate.now(ZoneId.of("Asia/Shanghai")))
                    && !number.substring(14, 17).equals("000");
        } catch (RuntimeException ex) { return false; }
    }

    private static boolean checksum(String number) {
        int[] weights = {7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2};
        int total = 0;
        for (int i = 0; i < 17; i++) total += (number.charAt(i) - '0') * weights[i];
        return "10X98765432".charAt(total % 11) == number.charAt(17);
    }

    private static String decode(String text) {
        text = Parser.unescapeEntities(text, false);
        Matcher escape = ESCAPE.matcher(text);
        StringBuffer decoded = new StringBuffer();
        while (escape.find()) escape.appendReplacement(decoded, Matcher.quoteReplacement(
                String.valueOf((char) Integer.parseInt(escape.group(1) == null ? escape.group(2) : escape.group(1), 16))));
        escape.appendTail(decoded);
        return decoded.toString();
    }

    /** 诊断摘要及运行日志不保留完整号码，避免新检测结果造成二次暴露。 */
    public static String redact(String text) {
        if (text == null) return null;
        text = decode(text);
        Matcher ids = ID.matcher(text);
        StringBuffer masked = new StringBuffer();
        while (ids.find()) ids.appendReplacement(masked, mask(ids.group()));
        ids.appendTail(masked);
        Matcher mobiles = PHONE.matcher(masked);
        StringBuffer result = new StringBuffer();
        while (mobiles.find()) mobiles.appendReplacement(result, mask(mobiles.group(1)));
        mobiles.appendTail(result);
        return result.toString();
    }
}
