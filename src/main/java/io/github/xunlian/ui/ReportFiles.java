package io.github.xunlian.ui;

import io.github.xunlian.crawler.Crawler;
import io.github.xunlian.util.UrlUtil;
import java.awt.Component;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import javax.swing.JFileChooser;
import javax.swing.JOptionPane;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * 统一巡检结果的导出名称、扩展名和覆盖确认。
 *
 * @author zanghaibin
 */
enum ReportFiles {
    LINKS_HTML("链接检查报告", "html"),
    LINKS_CSV("链接检查报告", "csv"),
    SENSITIVE("敏感信息检测报告", "csv"),
    TEXT("错敏词检测报告", "csv");

    private final String title;
    private final String extension;

    ReportFiles(String title, String extension) {
        this.title = title;
        this.extension = extension;
    }

    String name(List<Crawler.Summary> summaries) {
        String site = "report";
        if (summaries.size() == 1) {
            String host = UrlUtil.hostOf(summaries.get(0).startUrl);
            if (!host.isEmpty()) site = host.replace(':', '_');
        } else if (summaries.size() > 1) {
            site = "批量" + summaries.size() + "站点汇总";
        }
        long started = summaries.stream().mapToLong(s -> s.startTime).filter(t -> t > 0).min().orElse(0);
        String stamp = started == 0 ? "时间未知" : new SimpleDateFormat("yyyyMMdd_HHmm", Locale.ROOT).format(new Date(started));
        return title + "_" + site + "_" + stamp + "." + extension;
    }

    File availableFile(File directory, List<Crawler.Summary> summaries) {
        String name = name(summaries);
        File file = new File(directory, name);
        String stem = name.substring(0, name.lastIndexOf('.'));
        for (int index = 2; file.exists(); index++)
            file = new File(directory, stem + "_" + index + "." + extension);
        return file;
    }

    File choose(Component parent, List<Crawler.Summary> summaries) {
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new File(name(summaries)));
        chooser.setFileFilter(new FileNameExtensionFilter(title + " (*." + extension + ")", extension));
        if (chooser.showSaveDialog(parent) != JFileChooser.APPROVE_OPTION) return null;
        File file = chooser.getSelectedFile();
        if (!file.getName().toLowerCase(Locale.ROOT).endsWith("." + extension))
            file = new File(file.getParentFile(), file.getName() + "." + extension);
        if (file.exists() && JOptionPane.showConfirmDialog(parent, "文件已存在，是否覆盖？", "导出",
                JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return null;
        return file;
    }
}
