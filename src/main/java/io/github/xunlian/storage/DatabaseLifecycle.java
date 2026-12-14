package io.github.xunlian.storage;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按数据库路径跟踪应用连接，关闭时阻止新连接并等待现有事务释放。
 *
 * @author zanghaibin
 */
final class DatabaseLifecycle {
    private static final ConcurrentHashMap<Path, DatabaseLifecycle> STATES = new ConcurrentHashMap<>();
    private int active;
    private boolean closing;

    /**
     * 提供已初始化数据库连接的工厂。
     *
     * @author zanghaibin
     */
    interface ConnectionFactory {
        Connection open() throws IOException;
    }

    static Connection open(Path path, ConnectionFactory factory) throws IOException {
        DatabaseLifecycle state = STATES.computeIfAbsent(path, ignored -> new DatabaseLifecycle());
        synchronized (state) {
            if (state.closing) throw new IOException("数据库正在关闭，请稍后重试");
            state.active++;
        }
        try {
            Connection connection = factory.open();
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[] {Connection.class}, new java.lang.reflect.InvocationHandler() {
                        private boolean closed;

                        @Override public synchronized Object invoke(Object proxy, java.lang.reflect.Method method,
                                Object[] args) throws Throwable {
                            if (method.getName().equals("close")) {
                                if (!closed) {
                                    // 只有底层连接成功关闭后才允许退出。
                                    connection.close();
                                    closed = true;
                                    release(state);
                                }
                                return null;
                            }
                            try { return method.invoke(connection, args); }
                            catch (InvocationTargetException ex) { throw ex.getCause(); }
                        }
                    });
        } catch (IOException | RuntimeException ex) {
            release(state);
            throw ex;
        }
    }

    private static void release(DatabaseLifecycle state) {
        synchronized (state) {
            state.active--;
            state.notifyAll();
        }
    }

    static void shutdown(Path path) throws IOException {
        DatabaseLifecycle state = STATES.computeIfAbsent(path, ignored -> new DatabaseLifecycle());
        synchronized (state) {
            if (state.closing) throw new IOException("数据库正在关闭");
            state.closing = true;
            boolean success = false;
            try {
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
                while (state.active > 0) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) throw new IOException("仍有数据正在保存，已取消退出，请稍后重试");
                    java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(state, remaining);
                }
                if (java.nio.file.Files.exists(Path.of(path + ".mv.db"))) {
                    try (Connection connection = DriverManager.getConnection(
                            "jdbc:h2:file:" + path.toString().replace('\\', '/') + ";IFEXISTS=TRUE", "sa", "");
                            var statement = connection.createStatement()) {
                        statement.execute("SHUTDOWN");
                    }
                }
                success = true;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("数据库关闭被中断，已取消退出", ex);
            } catch (SQLException ex) {
                throw new IOException("数据库关闭失败，已取消退出", ex);
            } finally {
                state.closing = success;
                state.notifyAll();
            }
        }
    }
}
