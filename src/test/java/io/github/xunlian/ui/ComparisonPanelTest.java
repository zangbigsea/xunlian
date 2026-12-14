package io.github.xunlian.ui;

import io.github.xunlian.model.*;
import org.junit.Test;
import javax.swing.*;
import java.awt.*;
import static io.github.xunlian.model.ScanComparisonTest.*;
import static org.junit.Assert.*;

/**
 * 验证对比界面的筛选、排序后选行与证据查看，确保行索引始终对应同一结果。
 *
 * @author zanghaibin
 */
public class ComparisonPanelTest {
    @Test public void filtersAndSelectsEvidenceAfterSorting() throws Exception {
        LinkRecord old=new LinkRecord("example.test","https://example.test/fixed",true);old.status=404;old.level=LinkRecord.Level.BROKEN;
        LinkRecord fixed=new LinkRecord(old.site,old.url,true);fixed.status=200;fixed.level=LinkRecord.Level.OK;
        LinkRecord added=new LinkRecord(old.site,"https://example.test/new",true);added.status=404;added.level=LinkRecord.Level.BROKEN;
        var result=ScanComparison.compare(entry("before"),snapshot(old),entry("after"),snapshot(fixed,added));
        SwingUtilities.invokeAndWait(()->{
            var panel=new ComparisonPanel(result);JTable table=(JTable)find(panel,JTable.class);JComboBox<?> filter=(JComboBox<?>)find(panel,JComboBox.class);
            assertEquals(2,table.getRowCount());filter.setSelectedIndex(ScanComparison.Outcome.RECOVERED.ordinal()+1);
            assertEquals(1,table.getRowCount());assertEquals(old.url,table.getValueAt(0,2));
            filter.setSelectedIndex(0);table.getRowSorter().toggleSortOrder(2);table.setRowSelectionInterval(0,0);
            assertTrue(table.editCellAt(0, 5));
            JPanel actions = (JPanel)table.getEditorComponent();
            ((JButton)actions.getComponent(0)).doClick();
            ResultDetailsPane split=(ResultDetailsPane)find(panel,ResultDetailsPane.class);
            JTextArea details=(JTextArea)find((Container)split.getRightComponent(),JTextArea.class);
            assertTrue(details.getText().contains("对比结论："+table.getValueAt(0,0)));
            assertTrue(details.getText().contains(table.getValueAt(0,2).toString()));
            JTextField search=(JTextField)find(panel,JTextField.class);search.setText("missing");assertEquals(0,table.getRowCount());
            search.setText("new");assertEquals(1,table.getRowCount());assertEquals(added.url,table.getValueAt(0,2));
        });
    }
    private static Component find(Container root,Class<?> type){
        for(Component child:root.getComponents()){
            if(type.isInstance(child))return child;
            if(child instanceof Container c){Component found=find(c,type);if(found!=null)return found;}
        }return null;
    }
}
