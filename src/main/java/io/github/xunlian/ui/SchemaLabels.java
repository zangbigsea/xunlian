package io.github.xunlian.ui;

import java.util.Map;

/**
 * 数据查询界面使用的内置表与字段中英文对照。
 *
 * <p>覆盖巡链 PUBLIC 模式下的全部内置表；未知表或字段不显示说明。表内字段优先于
 * 通用字段对照，例如 WCM_DETECT_WORD.ORDINAL 显示词库排序，SCAN_LINK.ORDINAL 显示序号。
 *
 * @author zanghaibin
 */
final class SchemaLabels {
    private static final Map<String, String> TABLES =
            Map.of(
                    "APP_CONFIG", "应用配置（键值存储）",
                    "SCAN_RUN", "检测执行记录",
                    "SCAN_LINK", "链接检测结果",
                    "MANUAL_REVIEW", "人工复核结论",
                    "MANUAL_REVIEW_EVENT", "人工复核操作事件",
                    "SCAN_CHECKPOINT", "扫描断点",
                    "SCAN_CHECKPOINT_LINK", "断点链接明细",
                    "WCM_DETECT_WORD", "错敏词词库");

    private static final Map<String, String> COMMON_COLUMNS =
            Map.ofEntries(
                    Map.entry("ID", "编号"),
                    Map.entry("RUN_ID", "检测执行编号"),
                    Map.entry("NAME", "任务名称"),
                    Map.entry("KIND", "任务种类"),
                    Map.entry("STARTED", "开始时间（毫秒时间戳）"),
                    Map.entry("FINISHED", "结束时间（毫秒时间戳）"),
                    Map.entry("STATE", "执行状态"),
                    Map.entry("CHECKED", "已检查链接数"),
                    Map.entry("BROKEN", "失效链接数"),
                    Map.entry("WARN", "警告链接数"),
                    Map.entry("SUMMARIES", "站点汇总（JSON）"),
                    Map.entry("SCHEMA_VERSION", "结构版本"),
                    Map.entry("TASK_ID", "定时任务编号"),
                    Map.entry("SENSITIVE_COUNT", "敏感信息命中数"),
                    Map.entry("TEXT_COUNT", "错敏词命中数"),
                    Map.entry("CONFIG_KEY", "配置键"),
                    Map.entry("CONTENT", "内容（JSON）"),
                    Map.entry("ORDINAL", "序号"),
                    Map.entry("RULE_KEY", "规则键"),
                    Map.entry("UPDATED", "更新时间（毫秒时间戳）"),
                    Map.entry("PAYLOAD", "断点内容（JSON）"),
                    Map.entry("RECORD_ID", "记录编号"),
                    Map.entry("SITE_INDEX", "站点序号"),
                    Map.entry("RECORD_KEY", "记录键"),
                    Map.entry("EXCLUDED", "是否已排除"),
                    Map.entry("DIGEST", "内容指纹"));

    private static final Map<String, Map<String, String>> TABLE_COLUMNS =
            Map.of(
                    "WCM_DETECT_WORD",
                    Map.of(
                            "PROFILE", "词库范围（空=默认词库，站点词库为主机名）",
                            "WORD", "词语",
                            "DETECT_TYPE", "红黑类型（black 问题词 / red 白名单）",
                            "ERROR_TYPE", "错误类型（分类）",
                            "SUGGESTION", "修改建议（替换词）",
                            "SUGGESTION_DESC", "建议说明",
                            "ERROR_LEVEL", "错误级别",
                            "SITE_HOST", "限定站点（规则级主机名）",
                            "ORDINAL", "词库排序"));

    private SchemaLabels() {}

    /** 返回表的中文名称；未知表返回 null。 */
    static String table(String name) {
        return TABLES.get(name);
    }

    /** 返回字段的中文名称，表内字段优先于通用对照；未知字段返回 null。 */
    static String column(String table, String column) {
        Map<String, String> specific = TABLE_COLUMNS.get(table);
        if (specific != null && specific.containsKey(column)) return specific.get(column);
        return COMMON_COLUMNS.get(column);
    }
}
