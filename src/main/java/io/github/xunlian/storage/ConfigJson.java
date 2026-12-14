package io.github.xunlian.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;

import io.github.xunlian.config.TextDetectionConfig;

import java.lang.reflect.Modifier;
import java.lang.reflect.Type;

/**
 * 数据库持久化共用的 JSON 序列化器：排除静态及私有字段，且不内嵌错敏词词库全文。
 *
 * <p>词库规则保存在独立的 wcm_detect_word 表中。序列化时固定写入空的 rulesCsv，
 * 读取时保留旧数据内嵌的词库；缺少该字段的配置视为词库存于独立表，由调用方通过
 * DetectWordStore 按配置范围回填。
 *
 * @author zanghaibin
 */
final class ConfigJson {
    private static final Gson PLAIN = new Gson();

    static final Gson GSON =
            new GsonBuilder()
                    .excludeFieldsWithModifiers(Modifier.STATIC, Modifier.PRIVATE)
                    .registerTypeAdapter(TextDetectionConfig.class, new DictionaryAdapter())
                    .create();

    private ConfigJson() {}

    /**
     * 序列化时清空 rulesCsv，反序列化时缺少该字段则置空以等待独立表回填。
     *
     * @author zanghaibin
     */
    private static final class DictionaryAdapter
            implements JsonSerializer<TextDetectionConfig>, JsonDeserializer<TextDetectionConfig> {
        @Override
        public JsonElement serialize(
                TextDetectionConfig config, Type type, JsonSerializationContext context) {
            if (config == null) return JsonNull.INSTANCE;
            JsonObject object = PLAIN.toJsonTree(config).getAsJsonObject();
            object.addProperty("rulesCsv", "");
            return object;
        }

        @Override
        public TextDetectionConfig deserialize(
                JsonElement json, Type type, JsonDeserializationContext context) {
            if (json.isJsonNull()) return null;
            TextDetectionConfig config = PLAIN.fromJson(json, TextDetectionConfig.class);
            if (config != null && !json.getAsJsonObject().has("rulesCsv")) config.rulesCsv = "";
            return config;
        }
    }
}
