package io.github.xunlian.browser;

import java.io.File;

/**
 * 定位随程序独立部署的浏览器可执行文件与驱动程序路径。
 *
 * @author zanghaibin
 */
final class BrowserRuntime {

    private BrowserRuntime() {}

    static File runtimeFile(String property, String relative) {
        String configured = System.getProperty(property);
        if (configured != null && !configured.isBlank()) return new File(configured);
        File local = new File(relative);
        if (local.isFile()) return local;
        try {
            File source = new File(BrowserRuntime.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            return new File(source.isFile() ? source.getParentFile() : source, relative);
        } catch (Exception ex) { return local; }
    }
}
