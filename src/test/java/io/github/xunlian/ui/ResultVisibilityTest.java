package io.github.xunlian.ui;

import static org.junit.Assert.*;

import io.github.xunlian.http.HttpFetcher;
import io.github.xunlian.model.LinkRecord;

import org.junit.Test;

import java.util.*;

import javax.swing.*;
import javax.swing.table.*;

/**
 * 验证状态码筛选与警告、正常及站外开关共同生效，并验证勾选后表格立即刷新。
 *
 * @author zanghaibin
 */
public class ResultVisibilityTest {
    @Test
    public void togglingWarningRefreshesFilteredRows() throws Exception {
        SwingUtilities.invokeAndWait(
                () -> {
                    List<LinkRecord> records =
                            List.of(
                                    record(521, true),
                                    record(412, true),
                                    record(403, true),
                                    record(200, true));
                    Set<Integer> statuses = new LinkedHashSet<>(Set.of(521, 412, 403, 200));
                    JCheckBox warnings = new JCheckBox("显示警告", true);
                    JCheckBox ok = new JCheckBox("显示正常", false);
                    DefaultTableModel model = new DefaultTableModel(new Object[] {"状态"}, 4);
                    JTable table = new JTable(model);
                    TableRowSorter<DefaultTableModel> sorter = new TableRowSorter<>(model);
                    table.setRowSorter(sorter);
                    sorter.setRowFilter(
                            new RowFilter<>() {
                                @Override
                                public boolean include(
                                        Entry<? extends DefaultTableModel, ? extends Integer> row) {
                                    return MainFrame.matchesVisibility(
                                            records.get(row.getIdentifier()),
                                            statuses,
                                            warnings.isSelected(),
                                            ok.isSelected(),
                                            true);
                                }
                            });
                    warnings.addActionListener(e -> sorter.sort());
                    ok.addActionListener(e -> sorter.sort());
                    assertEquals(3, table.getRowCount());
                    warnings.doClick();
                    assertEquals(1, table.getRowCount());
                    assertEquals(0, table.convertRowIndexToModel(0));
                    warnings.doClick();
                    assertEquals(3, table.getRowCount());
                    ok.doClick();
                    assertEquals(4, table.getRowCount());
                });
    }

    @Test
    public void filtersIntersectWithStatusAndExternalSwitches() {
        assertFalse(MainFrame.matchesVisibility(record(412, true), Set.of(412), false, true, true));
        assertFalse(MainFrame.matchesVisibility(record(200, true), Set.of(200), true, false, true));
        assertFalse(
                MainFrame.matchesVisibility(record(404, false), Set.of(404), true, true, false));
        assertFalse(MainFrame.matchesVisibility(record(404, true), Set.of(412), true, true, true));
        assertTrue(MainFrame.matchesVisibility(record(404, true), Set.of(), false, false, false));
        assertTrue(MainFrame.matchesVisibility(record(412, true), Set.of(), true, false, true));
        assertFalse(MainFrame.matchesVisibility(record(412, true), Set.of(), false, false, true));
    }

    private LinkRecord record(int status, boolean internal) {
        LinkRecord record = new LinkRecord("https://example.test/", internal);
        HttpFetcher.Response response = new HttpFetcher.Response();
        response.status = status;
        record.apply(response);
        return record;
    }
}
