package com.dyrnq.sbs.e2e;

import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.TestExecutionExceptionHandler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * 测试失败时把容器侧的日志尾部带进失败信息。
 *
 * <p>e2e 测的是容器行为，失败往往发生在容器里（比如某个异常被吞了），
 * 光看断言信息只能看到表象。把日志尾巴贴上去能省掉一轮"手动重启容器复现"。</p>
 */
class ContainerLogDumpExtension implements TestExecutionExceptionHandler {

    private static final int LOG_TAIL_LINES = 60;

    @Override
    public void handleTestExecutionException(ExtensionContext context, Throwable throwable) throws Throwable {
        String log = tail(ContainerApp.lastLogFile(), LOG_TAIL_LINES);
        if (log.isBlank()) {
            throw throwable;
        }
        throw new AssertionError(throwable.getMessage()
                + System.lineSeparator()
                + System.lineSeparator()
                + "===== 容器 " + ContainerApp.lastModule() + " 的日志（尾部 " + LOG_TAIL_LINES + " 行） ====="
                + System.lineSeparator()
                + log, throwable);
    }

    /**
     * 取日志文件的最后若干行。
     */
    static String tail(String logFile, int lines) {
        if (logFile == null || logFile.isBlank()) {
            return "";
        }
        Path path = Paths.get(logFile);
        if (!Files.isRegularFile(path)) {
            return "";
        }
        List<String> all;
        try {
            all = Files.readAllLines(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "(读取容器日志失败: " + e.getMessage() + ")";
        }
        List<String> tail = new ArrayList<>(all.subList(Math.max(0, all.size() - lines), all.size()));
        return String.join(System.lineSeparator(), tail);
    }
}
