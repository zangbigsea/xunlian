package io.github.xunlian.ui;

import io.github.xunlian.schedule.CronSchedule;
import io.github.xunlian.schedule.ScheduledTask;
import io.github.xunlian.schedule.*;

import java.awt.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

import javax.swing.*;

/**
 * 用简单表单生成常用 Cron 规则，展示表达式与下次执行时间，无需手写表达式。
 *
 * @author zanghaibin
 */
public class CronEditorPanel extends JPanel {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private final JComboBox<String> mode =
            new JComboBox<>(new String[] {"仅一次", "每隔 N 分钟", "每小时", "每天", "每周", "每月"});
    private final JComboBox<Integer> interval =
            new JComboBox<>(new Integer[] {1, 2, 3, 5, 10, 15, 20, 30});
    private final JSpinner hour = new JSpinner(new SpinnerNumberModel(9, 0, 23, 1));
    private final JSpinner minute = new JSpinner(new SpinnerNumberModel(0, 0, 59, 1));
    private final JComboBox<String> weekday =
            new JComboBox<>(new String[] {"周一", "周二", "周三", "周四", "周五", "周六", "周日"});
    private final JSpinner monthDay = new JSpinner(new SpinnerNumberModel(1, 1, 31, 1));
    private final JSpinner once =
            new JSpinner(
                    new SpinnerDateModel(
                            Date.from(Instant.now().plusSeconds(300)),
                            null,
                            null,
                            Calendar.MINUTE));
    private final JLabel expressionLabel = new JLabel();
    private final JLabel nextLabel = new JLabel();
    private final JPanel dateRow;
    private final JPanel intervalRow;
    private final JPanel weekRow;
    private final JPanel dayRow;
    private final JPanel clockRow;

    public CronEditorPanel(ScheduledTask task) {
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        JSpinner.DateEditor editor = new JSpinner.DateEditor(once, "yyyy-MM-dd HH:mm:ss");
        editor.getFormat().setTimeZone(TimeZone.getTimeZone(ZONE));
        once.setEditor(editor);
        add(row("执行频次", mode));
        dateRow = row("执行时间（北京时间）", once);
        add(dateRow);
        intervalRow = row("间隔分钟（整点对齐）", interval);
        add(intervalRow);
        weekRow = row("星期", weekday);
        add(weekRow);
        dayRow = row("每月几号（无此日期则跳过）", monthDay);
        add(dayRow);
        JPanel clock = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        clock.add(hour);
        clock.add(new JLabel("时"));
        clock.add(minute);
        clock.add(new JLabel("分"));
        clockRow = row("执行时刻（北京时间）", clock);
        add(clockRow);
        add(row("Cron", expressionLabel));
        add(row("下次执行", nextLabel));
        mode.setSelectedIndex(3);
        if (task != null) load(task);
        mode.addActionListener(e -> refresh());
        interval.addActionListener(e -> refresh());
        weekday.addActionListener(e -> refresh());
        for (JSpinner spinner : new JSpinner[] {hour, minute, monthDay, once})
            spinner.addChangeListener(e -> refresh());
        refresh();
    }

    private JPanel row(String label, JComponent field) {
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setBorder(BorderFactory.createEmptyBorder(4, 0, 4, 0));
        JLabel text = new JLabel(label);
        text.setPreferredSize(new Dimension(190, 25));
        row.add(text, BorderLayout.WEST);
        row.add(field, BorderLayout.CENTER);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        return row;
    }

    private void load(ScheduledTask task) {
        once.setValue(Date.from(task.nextRun()));
        var time = task.nextRun().atZone(ZONE);
        hour.setValue(time.getHour());
        minute.setValue(time.getMinute());
        weekday.setSelectedIndex(time.getDayOfWeek().getValue() - 1);
        monthDay.setValue(time.getDayOfMonth());
        if (task.cronExpression().isEmpty()) {
            long n = task.intervalMinutes();
            mode.setSelectedIndex(n == 0 ? 0 : n < 60 ? 1 : n == 60 ? 2 : n == 10080 ? 4 : 3);
            if (n < 60 && n > 0) {
                boolean supported = false;
                for (int i = 0; i < interval.getItemCount(); i++)
                    if (interval.getItemAt(i) == n) supported = true;
                if (supported) interval.setSelectedItem((int) n);
            }
            return;
        }
        String[] parts = task.cronExpression().split("\\s+");
        if (parts[1].startsWith("*/")) {
            mode.setSelectedIndex(1);
            interval.setSelectedItem(Integer.parseInt(parts[1].substring(2)));
        } else {
            minute.setValue(Integer.parseInt(parts[1]));
            if (parts[2].equals("*")) mode.setSelectedIndex(2);
            else {
                hour.setValue(Integer.parseInt(parts[2]));
                if (!parts[5].equals("?")) {
                    mode.setSelectedIndex(4);
                    int quartzDay = Integer.parseInt(parts[5]);
                    weekday.setSelectedIndex(quartzDay == 1 ? 6 : quartzDay - 2);
                } else if (!parts[3].equals("*")) {
                    mode.setSelectedIndex(5);
                    monthDay.setValue(Integer.parseInt(parts[3]));
                } else mode.setSelectedIndex(3);
            }
        }
        if (!expression().equals(String.join(" ", parts))) {
            throw new IllegalArgumentException("该 Cron 不属于表单支持的常用规则");
        }
    }

    /** 根据表单中的执行频次生成 Cron 表达式。 */
    public String expression() {
        int h = (Integer) hour.getValue(), m = (Integer) minute.getValue();
        int day = weekday.getSelectedIndex() == 6 ? 1 : weekday.getSelectedIndex() + 2;
        return switch (mode.getSelectedIndex()) {
            case 0 -> "";
            case 1 -> "0 */" + interval.getSelectedItem() + " * * * ?";
            case 2 -> "0 " + m + " * * * ?";
            case 3 -> "0 " + m + " " + h + " * * ?";
            case 4 -> "0 " + m + " " + h + " ? * " + day;
            default -> "0 " + m + " " + h + " " + monthDay.getValue() + " * ?";
        };
    }

    /** 解析表单中的执行时间，并计算任务首次执行时刻。 */
    public Instant executionTime() throws java.text.ParseException {
        for (JSpinner spinner : new JSpinner[] {hour, minute, monthDay, once}) spinner.commitEdit();
        return expression().isEmpty()
                ? ((Date) once.getValue()).toInstant()
                : CronSchedule.next(expression(), Instant.now());
    }

    private void refresh() {
        int selected = mode.getSelectedIndex();
        dateRow.setVisible(selected == 0);
        intervalRow.setVisible(selected == 1);
        weekRow.setVisible(selected == 4);
        dayRow.setVisible(selected == 5);
        clockRow.setVisible(selected >= 2);
        hour.setEnabled(selected != 2);
        try {
            String cron = expression();
            expressionLabel.setText(cron.isEmpty() ? "单次任务，不使用 Cron" : cron);
            Instant next =
                    cron.isEmpty()
                            ? ((Date) once.getValue()).toInstant()
                            : CronSchedule.next(cron, Instant.now());
            nextLabel.setText(
                    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZONE).format(next));
        } catch (RuntimeException ex) {
            nextLabel.setText("规则无效，请检查输入");
        }
        revalidate();
        repaint();
    }
}
