package io.github.xunlian.ui;

import io.github.xunlian.storage.*;
import java.awt.*;
import java.util.List;
import javax.swing.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * 通过真实鼠标悬停验证历史状态提示能够实际弹出。
 *
 * @author zanghaibin
 */
public class HistoryTooltipTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder(new java.io.File("target"));
    @Test public void hoverShowsStatusTooltip() throws Exception {
        Assume.assumeFalse(GraphicsEnvironment.isHeadless());
        ScanHistoryStore store = new ScanHistoryStore(new AppDatabase(folder.getRoot().toPath().resolve("tips")));
        String id = store.start("tooltip", "manual");
        store.save(id, List.of(), List.of(), false);
        JFrame[] frame = new JFrame[1];
        JTable[] table = new JTable[1];
        java.util.concurrent.atomic.AtomicInteger moves = new java.util.concurrent.atomic.AtomicInteger();
        try {
            SwingUtilities.invokeAndWait(() -> {
                UiTheme.install();
                frame[0] = new JFrame("状态提示验证");
                HistoryPanel panel = new HistoryPanel(store);
                frame[0].setContentPane(panel);
                frame[0].setSize(1100, 500);
                frame[0].setLocation(100, 100);
                frame[0].setVisible(true);
                frame[0].toFront();
                frame[0].requestFocus();
                table[0] = findTable(panel);
                table[0].getTableHeader().addMouseMotionListener(new java.awt.event.MouseMotionAdapter() {
                    @Override public void mouseMoved(java.awt.event.MouseEvent event) { moves.incrementAndGet(); }
                });
            });
            Robot robot = new Robot();
            robot.delay(1000);
            Point[] point = new Point[1];
            SwingUtilities.invokeAndWait(() -> {
                Rectangle cell = table[0].getTableHeader().getHeaderRect(3);
                point[0] = table[0].getTableHeader().getLocationOnScreen();
                point[0].translate(cell.x + cell.width / 2, cell.y + cell.height / 2);
            });
            robot.mouseMove(20, 20);
            robot.delay(200);
            robot.mouseMove(point[0].x, point[0].y);
            boolean[] shown = {false};
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            while (!shown[0] && System.nanoTime() < deadline) {
                robot.delay(100);
                SwingUtilities.invokeAndWait(() -> {
                    for (Window window : Window.getWindows()) shown[0] |= hasTip(window);
                });
            }
            assertTrue("实际悬停后应出现状态提示；鼠标事件=" + moves.get() + "；目标=" + point[0]
                    + "；实际=" + MouseInfo.getPointerInfo().getLocation() + "；窗口激活=" + frame[0].isActive(), shown[0]);
        } finally {
            if (frame[0] != null) SwingUtilities.invokeAndWait(() -> frame[0].dispose());
        }
    }
    private static JTable findTable(Container root) {
        for (Component child : root.getComponents()) {
            if (child instanceof JTable table) return table;
            if (child instanceof Container container) {
                JTable result = findTable(container);
                if (result != null) return result;
            }
        }
        return null;
    }
    private static boolean hasTip(Component root) {
        if (root instanceof JToolTip tip && tip.isShowing()
                && tip.getTipText().contains("部分完成")) return true;
        if (root instanceof Container container)
            for (Component child : container.getComponents()) if (hasTip(child)) return true;
        return false;
    }
}
