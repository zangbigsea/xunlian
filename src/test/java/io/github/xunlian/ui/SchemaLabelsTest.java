package io.github.xunlian.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/**
 * 验证内置表与字段的中英文对照覆盖数据查询页展示所需的数据库对象。
 *
 * @author zanghaibin
 */
public class SchemaLabelsTest {

    @Test public void builtinTablesHaveChineseLabels() {
        for (String table : new String[] {"APP_CONFIG", "SCAN_RUN", "SCAN_LINK", "MANUAL_REVIEW",
                "MANUAL_REVIEW_EVENT", "SCAN_CHECKPOINT", "SCAN_CHECKPOINT_LINK", "WCM_DETECT_WORD"}) {
            assertNotNull("缺少表说明：" + table, SchemaLabels.table(table));
        }
        assertEquals("错敏词词库", SchemaLabels.table("WCM_DETECT_WORD"));
        // 未知表不显示说明
        assertNull(SchemaLabels.table("NOT_A_TABLE"));
    }

    @Test public void columnsPreferTableSpecificLabelsOverCommonOnes() {
        // 表内字段优先于通用字段对照
        assertEquals("词库排序", SchemaLabels.column("WCM_DETECT_WORD", "ORDINAL"));
        assertEquals("序号", SchemaLabels.column("SCAN_LINK", "ORDINAL"));
        assertEquals("词库范围（空=默认词库，站点词库为主机名）",
                SchemaLabels.column("WCM_DETECT_WORD", "PROFILE"));
        // 通用字段对照跨表可用
        assertEquals("已检查链接数", SchemaLabels.column("SCAN_RUN", "CHECKED"));
        assertEquals("内容（JSON）", SchemaLabels.column("APP_CONFIG", "CONTENT"));
        // 未知字段不显示说明
        assertNull(SchemaLabels.column("WCM_DETECT_WORD", "NOT_A_COLUMN"));
    }
}
