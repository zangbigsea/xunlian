package io.github.xunlian.ui;

import io.github.xunlian.crawler.Crawler;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.swing.*;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * 验证阶段耗时与慢页面独立展示、数值排序及站点筛选，并渲染格式化后的分析界面。
 *
 * @author zanghaibin
 */
public class TimingAnalysisPanelTest {
    @Test public void displaysStagesAndSlowPagesWithNumericSortingAndSiteFilter() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            UiTheme.install();
            Crawler.Summary first = new Crawler.Summary();
            first.site = "alpha.test"; first.timingAvailable = true;
            first.durationMs = 72000; first.httpMs = 123456; first.browserMs = 88000;
            first.navigationMs = 35000; first.initialWaitMs = 24000; first.interactionMs = 29000;
            first.httpActive = 3; first.httpQueued = 10; first.browserActive = 1; first.browserQueued = 2;
            first.retryWaitMs = 5000; first.retries = 4; first.retryQueued = 1;
            first.slowPages = Map.of("https://alpha.test/slow", 9000L, "https://alpha.test/fast", 900L);
            Crawler.Summary second = new Crawler.Summary(); second.site = "beta.test";
            TimingAnalysisPanel panel = new TimingAnalysisPanel(List.of(first, second));
            List<JTable> tables = find(panel, JTable.class);
            JTable phases = tables.get(0), pages = tables.get(1);
            assertEquals(123456L, phases.getValueAt(1, 2));
            assertEquals(3, phases.getValueAt(1, 3));
            assertEquals(10, phases.getValueAt(1, 4));
            assertNull(phases.getValueAt(8, 2));
            assertEquals("https://alpha.test/slow", pages.getValueAt(0, 1));
            pages.getRowSorter().setSortKeys(List.of(new RowSorter.SortKey(2, SortOrder.ASCENDING)));
            assertEquals(900L, pages.getValueAt(0, 2));
            find(panel, JComboBox.class).get(0).setSelectedItem("beta.test");
            assertEquals(7, phases.getRowCount()); assertEquals(0, pages.getRowCount());
            find(panel, JComboBox.class).get(0).setSelectedIndex(0);
            panel.setSize(1040, 560); panel.addNotify(); layout(panel);
            BufferedImage image = new BufferedImage(1040, 560, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = image.createGraphics(); panel.printAll(graphics); graphics.dispose();
            try { javax.imageio.ImageIO.write(image, "png", new java.io.File("target/timing-analysis-preview.png")); }
            catch (Exception ex) { throw new AssertionError(ex); }
            panel.removeNotify();
        });
    }
    private static void layout(Container root) {
        root.doLayout(); for (Component child : root.getComponents()) if (child instanceof Container c) layout(c);
    }
    private static <T extends Component> List<T> find(Component root, Class<T> type) {
        List<T> found = new ArrayList<>(); if (type.isInstance(root)) found.add(type.cast(root));
        if (root instanceof Container c) for (Component child : c.getComponents()) found.addAll(find(child, type));
        return found;
    }
}
