package io.github.xunlian.config;

import java.net.URI;

/**
 * 保存词库和大模型校对参数，仅持久化 API Key 密文。
 *
 * @author zanghaibin
 */
public final class TextDetectionConfig {
    public boolean dictionaryEnabled;
    public boolean modelEnabled;
    public String rulesCsv = io.github.xunlian.text.WordDictionary.defaults();
    public int dictionarySeedVersion;
    public String dictionaryRevision = "";

    /** 首次补入当前默认规则；已初始化词库只更新版本标记，保留用户配置与删除决定。 */
    public boolean initializeDictionary() {
        boolean migrated = migrateWhitelist();
        if (dictionarySeedVersion >= io.github.xunlian.text.DictionaryGovernance.VERSION) return migrated;
        if (dictionarySeedVersion >= 1) {
            dictionarySeedVersion = io.github.xunlian.text.DictionaryGovernance.VERSION;
            return true;
        }
        var current = new java.util.ArrayList<>(io.github.xunlian.text.WordDictionary.parse(rulesCsv));
        for (var initial : io.github.xunlian.text.WordDictionary.parse(io.github.xunlian.text.WordDictionary.defaults())) {
            var seed = initial;
            if (current.stream().noneMatch(r -> r.word().equals(initial.word()) && r.detectType().equals(initial.detectType()))) {
                if (current.stream().anyMatch(r -> r.id().equals(initial.id())))
                    seed = new io.github.xunlian.text.WordDictionary.Rule(java.util.UUID.randomUUID().toString().replace("-", ""),
                            seed.word(), seed.detectType(), seed.category(), seed.replacement(), seed.description(), seed.severity(), seed.host());
                current.add(seed);
            }
        }
        rulesCsv = io.github.xunlian.text.WordDictionary.export(current);
        dictionarySeedVersion = io.github.xunlian.text.DictionaryGovernance.VERSION;
        return true;
    }

    /** 将旧版独立白名单迁入结构化词库，迁移后仅保留一种管理入口。 */
    public boolean migrateWhitelist() {
        if (whitelist == null || whitelist.isBlank()) return false;
        var current = new java.util.ArrayList<>(io.github.xunlian.text.WordDictionary.parse(rulesCsv));
        whitelist.lines().map(String::trim).filter(word -> !word.isEmpty()).distinct().forEach(word -> {
            if (current.stream().noneMatch(r -> r.detectType().equals("red") && r.word().equals(word)))
                current.add(new io.github.xunlian.text.WordDictionary.Rule(java.util.UUID.randomUUID().toString().replace("-", ""),
                        word, "red", "", "", "", "", ""));
        });
        rulesCsv = io.github.xunlian.text.WordDictionary.export(current);
        whitelist = "";
        return true;
    }

    public String whitelist = "";
    public String endpoint = "";
    public String model = "";
    public String encryptedApiKey = "";

    public String apiKey() throws java.io.IOException {
        return encryptedApiKey == null || encryptedApiKey.isEmpty() ? "" : io.github.xunlian.storage.ModelApiKeyCipher.decrypt(encryptedApiKey);
    }

    public void setApiKey(String key) throws java.io.IOException {
        if (key == null || key.isBlank()) { encryptedApiKey = ""; return; }
        if (key.indexOf('\r') >= 0 || key.indexOf('\n') >= 0) throw new IllegalArgumentException("API Key 不能包含换行");
        try { if (key.equals(apiKey())) return; } catch (java.io.IOException ex) { /* 允许替换损坏或无法解密的旧密钥。 */ }
        encryptedApiKey = io.github.xunlian.storage.ModelApiKeyCipher.encrypt(key);
    }
    public String requirements = "检测中文错别字、不规范用词、名称表述和疑似敏感内容。结合上下文判断，保留人名、地名和专业术语；没有依据不要报错。";
    public int timeoutSeconds = 30;
    public int maxCharacters = 20000;
    public int maxModelRequests = 1000;
    public int maxOutputTokens = 512;
    public double temperature = 0.7;

    public boolean enabled() { return dictionaryEnabled || modelEnabled; }

    public TextDetectionConfig copy() {
        return new com.google.gson.Gson().fromJson(new com.google.gson.Gson().toJson(this), TextDetectionConfig.class);
    }

    public void validate() {
        if (rulesCsv == null || whitelist == null || requirements == null || endpoint == null
                || model == null || encryptedApiKey == null) throw new IllegalArgumentException("错敏词配置不能为 null");
        if (timeoutSeconds < 1 || timeoutSeconds > 300 || maxCharacters < 1000 || maxCharacters > 100000)
            throw new IllegalArgumentException("模型超时应为 1～300 秒，快照模型上限应为 1000～100000 字符");
        if (maxModelRequests < 1 || maxModelRequests > 100000) throw new IllegalArgumentException("单站模型请求上限应为 1～100000");
        if (maxOutputTokens < 128 || maxOutputTokens > 32768 || !Double.isFinite(temperature) || temperature < 0 || temperature > 2)
            throw new IllegalArgumentException("模型输出 Token 上限应为 128～32768，温度应为 0～2");
        if (modelEnabled) {
            URI uri;
            try { uri = URI.create(endpoint); }
            catch (IllegalArgumentException ex) { throw new IllegalArgumentException("模型接口地址无效"); }
            if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                    || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme())))
                throw new IllegalArgumentException("模型接口须使用 HTTP 或 HTTPS，地址中不能包含凭据、查询参数或片段");
            if (model.isBlank() || requirements.isBlank()) throw new IllegalArgumentException("请填写模型名称和检测要求");
        }
        io.github.xunlian.text.WordDictionary.parse(rulesCsv);
    }
}
