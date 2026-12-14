package io.github.xunlian.ui;

import com.formdev.flatlaf.FlatLightLaf;

import java.awt.*;

import javax.swing.*;
import javax.swing.border.AbstractBorder;

/**
 * 统一桌面应用的浅色主题、卡片、文字层级及操作按钮样式。
 *
 * @author zanghaibin
 */
public final class UiTheme {
    public static final Color BACKGROUND = new Color(0xF3F5F9);
    public static final Color TEXT = new Color(0x1D2939);
    public static final Color MUTED = new Color(0x667085);
    public static final Color BLUE = new Color(0x3468EB);
    public static final Color RED = new Color(0xD92D20);
    public static final Color AMBER = new Color(0xB86E0B);

    private UiTheme() {}

    /** 安装浅色主题并设置应用通用的字体、颜色和组件尺寸。 */
    public static void install() {
        FlatLightLaf.setup();
        UIManager.put("defaultFont", new Font("Microsoft YaHei UI", Font.PLAIN, 13));
        UIManager.put("Panel.background", BACKGROUND);
        UIManager.put("Label.foreground", TEXT);
        UIManager.put("Component.arc", 10);
        UIManager.put("ComboBox.minimumHeight", 34);
        UIManager.put("TextComponent.minimumHeight", 34);
        UIManager.put("Spinner.minimumHeight", 34);
        UIManager.put("Button.minimumHeight", 34);
        UIManager.put("Button.arc", 10);
        UIManager.put("TextComponent.arc", 10);
        UIManager.put("Component.focusColor", BLUE);
        UIManager.put("Component.focusWidth", 1);
        UIManager.put("Button.margin", new Insets(8, 14, 8, 14));
        UIManager.put("Button.default.background", BLUE);
        UIManager.put("Button.default.foreground", Color.WHITE);
        UIManager.put("Button.default.focusedBackground", BLUE);
        UIManager.put("Button.default.focusedForeground", Color.WHITE);
        UIManager.put("Button.default.hoverBackground", new Color(0x2857CF));
        UIManager.put("Button.default.hoverForeground", Color.WHITE);
        UIManager.put("Button.default.pressedBackground", new Color(0x214AB5));
        UIManager.put("Button.default.pressedForeground", Color.WHITE);
        UIManager.put("TabbedPane.selectedBackground", Color.WHITE);
        UIManager.put("TabbedPane.underlineColor", BLUE);
        UIManager.put("TabbedPane.tabHeight", 44);
        UIManager.put("Table.rowHeight", 34);
        UIManager.put("Table.showHorizontalLines", false);
        UIManager.put("Table.showVerticalLines", false);
        UIManager.put("Table.alternateRowColor", new Color(0xF8FAFD));
        UIManager.put("Table.selectionBackground", new Color(0xE9EFFF));
        UIManager.put("Table.selectionForeground", TEXT);
        UIManager.put("Table.cellMargins", new Insets(0, 10, 0, 10));
        UIManager.put("TableHeader.height", 38);
        UIManager.put("TableHeader.background", new Color(0xF8FAFD));
        UIManager.put("TableHeader.foreground", MUTED);
        UIManager.put("ScrollPane.border", BorderFactory.createLineBorder(new Color(0xE4E7EC)));
        UIManager.put("SplitPane.dividerSize", 8);
        UIManager.put("ProgressBar.arc", 8);
        UIManager.put("ProgressBar.foreground", BLUE);
        UIManager.put("OptionPane.background", BACKGROUND);
    }

    /** 创建带圆角边框和统一内边距的卡片容器。 */
    public static JPanel card(LayoutManager layout) {
        JPanel panel = new JPanel(layout);
        panel.setBackground(Color.WHITE);
        panel.setBorder(new CardBorder());
        return panel;
    }

    /** 统一检测结果表格尺寸、选择方式、双击定位及所在页面打开行为。 */
    public static void configureResultTable(JTable table, java.util.function.IntConsumer openRow) {
        table.setRowHeight(34);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setToolTipText("双击结果行打开所在页面；点击“查看详情”查看详细证据");
        table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent event) {
                if (event.getButton() != java.awt.event.MouseEvent.BUTTON1 || event.getClickCount() != 2) return;
                int row = table.rowAtPoint(event.getPoint());
                if (row < 0) return;
                int column = table.columnAtPoint(event.getPoint());
                if (column >= 0 && java.util.Objects.equals(table.getClientProperty("result.detailsColumn"),
                        table.convertColumnIndexToModel(column))) return;
                table.setRowSelectionInterval(row, row);
                openRow.accept(table.convertRowIndexToModel(row));
            }
        });
    }

    /** 统一筛选栏内输入控件和操作按钮的高度，保留各字段所需宽度。 */
    public static void alignControls(Container container) {
        for (Component component : container.getComponents()) {
            if (component instanceof JComboBox<?> || component instanceof JTextField
                    || component instanceof JSpinner || component instanceof JButton) {
                Dimension size = component.getPreferredSize();
                component.setPreferredSize(new Dimension(size.width, 34));
            } else if (component instanceof JPanel nested) alignControls(nested);
        }
    }

    /** 以统一间距和合理字段宽度排列设置项，并将表单固定在左上方。 */
    public static JPanel settingsForm(Object... entries) {
        JPanel panel = new JPanel(new GridBagLayout());
        for (int i = 0; i < entries.length; i += 2) {
            GridBagConstraints c = new GridBagConstraints();
            c.insets = new Insets(8, 12, 8, 12);
            c.anchor = GridBagConstraints.NORTHWEST;
            c.gridy = i / 2;
            JLabel label = new JLabel((String) entries[i]);
            label.setPreferredSize(new Dimension(label.getPreferredSize().width, 34));
            panel.add(label, c);
            c.gridx = 1;
            JComponent input = (JComponent) entries[i + 1];
            if (input instanceof JSpinner || input instanceof JComboBox<?>) {
                input.setPreferredSize(new Dimension(input instanceof JSpinner ? 160 : 320, 34));
            } else if (input instanceof JTextField) input.setPreferredSize(new Dimension(360, 34));
            else if (input instanceof JCheckBox) {
                Dimension size = input.getPreferredSize();
                input.setPreferredSize(new Dimension(size.width, 34));
            } else if (input instanceof JScrollPane) input.setPreferredSize(new Dimension(360, 110));
            panel.add(input, c);
        }
        GridBagConstraints space = new GridBagConstraints();
        space.gridx = 2; space.gridy = 0; space.weightx = 1;
        panel.add(new JPanel(), space);
        space.gridx = 0; space.gridy = entries.length / 2; space.gridwidth = 3;
        space.weighty = 1; space.fill = GridBagConstraints.BOTH;
        panel.add(new JPanel(), space);
        return panel;
    }

    /** 所有检测列表使用同一标题操作栏、站点筛选、搜索栏及表格容器。 */
    public static JPanel resultPanel(String title, JComponent selectors, JTextField search,
            JComponent actions, JComponent visibility, JTable table) {
        alignControls(selectors);
        alignControls(actions);
        search.setPreferredSize(new Dimension(search.getPreferredSize().width, 34));
        JPanel heading = new JPanel(new BorderLayout(12, 0));
        heading.add(title(title, 17), BorderLayout.WEST);
        heading.add(actions, BorderLayout.EAST);
        JPanel filters = new JPanel(new BorderLayout(8, 0));
        filters.add(selectors, BorderLayout.WEST);
        search.setColumns(12);
        filters.add(search, BorderLayout.CENTER);
        if (visibility != null) filters.add(visibility, BorderLayout.EAST);
        JPanel controls = new JPanel(new BorderLayout(0, 12));
        controls.add(heading, BorderLayout.NORTH);
        controls.add(filters, BorderLayout.CENTER);
        JPanel panel = card(new BorderLayout(0, 8));
        panel.add(controls, BorderLayout.NORTH);
        Object details = table.getClientProperty("result.detailsPane");
        if (details instanceof JComponent component) panel.add(component, BorderLayout.CENTER);
        else {
            JScrollPane scroll = new JScrollPane(table);
            scroll.setBorder(BorderFactory.createEmptyBorder());
            scroll.setMinimumSize(new Dimension(420, 120));
            panel.add(scroll, BorderLayout.CENTER);
        }
        transparentPanels(panel);
        return panel;
    }

    /** 统一使用系统浏览器打开检测结果所在的 HTTP/HTTPS 页面。 */
    public static void openResultPage(Component parent, String url) {
        try {
            java.net.URI uri = new java.net.URI(url);
            if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme()))
                throw new IllegalArgumentException("仅支持打开 HTTP/HTTPS 地址");
            Desktop.getDesktop().browse(uri);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(parent, "打开页面失败：" + ex.getMessage());
        }
    }

    /** 检测结果详情统一在可调整大小的独立窗口中展示，不占用列表空间。 */
    public static JDialog showResultDetails(Component parent, String title, String text) {
        JTextArea area = new JTextArea(text);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setMargin(new Insets(12, 14, 12, 14));
        area.setCaretPosition(0);
        return showResultDetails(parent, title, new JScrollPane(area));
    }

    /** 复用同一详情窗口外观，支持嵌入自定义组件。 */
    public static JDialog showResultDetails(Component parent, String title, JComponent detail) {
        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(parent), title, Dialog.ModalityType.MODELESS);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        JPanel content = new JPanel(new BorderLayout(0, 10));
        content.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        content.add(detail, BorderLayout.CENTER);
        JButton close = new JButton("关闭");
        close.addActionListener(e -> dialog.dispose());
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        actions.add(close);
        content.add(actions, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.setSize(800, 520);
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
        return dialog;
    }

    /** 创建指定字号的加粗标题标签。 */
    public static JLabel title(String text, int size) {
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(Font.BOLD, (float) size));
        return label;
    }

    /** 创建使用辅助文字颜色的标签。 */
    public static JLabel muted(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(MUTED);
        return label;
    }

    /** 统一表格操作及详情区文字按钮的外观。 */
    public static JPanel rowActionsPanel() {
        return new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0)) {
            @Override public void doLayout() {
                super.doLayout();
                for (Component child : getComponents()) child.setLocation(child.getX(), (getHeight() - child.getHeight()) / 2);
            }
        };
    }

    /** 统一行内按钮的尺寸、颜色和交互状态。 */
    public static void textButton(JButton button) {
        button.setMargin(new Insets(2, 6, 2, 6));
        button.setForeground(button.getText().contains("删除") ? RED : BLUE);
        button.putClientProperty("JButton.buttonType", "borderless");
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setPreferredSize(new Dimension(button.getPreferredSize().width, 30));
    }

    /** 将按钮设置为主操作样式。 */
    public static void primary(JButton button) {
        button.setBackground(BLUE);
        button.setForeground(Color.WHITE);
        button.putClientProperty("JButton.buttonType", null);
        button.putClientProperty(
                "FlatLaf.style",
                "background: #3468EB; foreground: #FFFFFF; focusedBackground: #3468EB;"
                        + " hoverBackground: #2857CF; pressedBackground: #214AB5");
        button.setFont(button.getFont().deriveFont(Font.BOLD));
    }

    /** 让卡片内部的布局容器透出统一白底，保留输入框和表格的独立背景。 */
    public static void transparentPanels(Container container) {
        for (Component component : container.getComponents()) {
            if (component instanceof JPanel panel) panel.setOpaque(false);
            if (component instanceof Container child) transparentPanels(child);
        }
    }

    /** 创建包含标题、可选说明和内容的卡片区域。 */
    public static JPanel section(String title, String description, JComponent content) {
        JPanel card = card(new BorderLayout(0, 12));
        JPanel heading = new JPanel(new BorderLayout(0, 4));
        heading.add(title(title, 17), BorderLayout.NORTH);
        if (description != null && !description.isBlank())
            heading.add(muted(description), BorderLayout.SOUTH);
        card.add(heading, BorderLayout.NORTH);
        card.add(content, BorderLayout.CENTER);
        transparentPanels(card);
        return card;
    }

    /**
     * 绘制细描边的圆角卡片边框，并提供一致的内部留白。
     *
     * @author zanghaibin
     */
    private static class CardBorder extends AbstractBorder {
        @Override
        public Insets getBorderInsets(Component c) {
            return new Insets(16, 18, 16, 18);
        }

        @Override
        public Insets getBorderInsets(Component c, Insets insets) {
            insets.set(16, 18, 16, 18);
            return insets;
        }

        @Override
        public void paintBorder(
                Component c, Graphics graphics, int x, int y, int width, int height) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new Color(0xE4E7EC));
            g.drawRoundRect(x, y, width - 1, height - 1, 14, 14);
            g.dispose();
        }
    }
}
