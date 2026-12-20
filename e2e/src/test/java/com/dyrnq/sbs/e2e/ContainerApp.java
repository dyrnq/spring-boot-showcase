package com.dyrnq.sbs.e2e;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * 以子进程方式启动某个容器模块打包出来的可执行 jar，并提供 HTTP 访问能力。
 *
 * <p>每个实例跑在独立的临时工作目录里，{@code uploads/} 也会落在那里，
 * 不会污染仓库目录。</p>
 */
final class ContainerApp implements AutoCloseable {

    private static final Duration READY_TIMEOUT = Duration.ofSeconds(120);

    /**
     * 最近一次启动的容器的日志文件。
     *
     * <p>{@link ContainerLogDumpExtension} 在测试失败时读它，把容器侧的异常带进失败信息。
     * {@code close()} 不能把它清掉 —— try-with-resources 是先关容器再抛异常，
     * 等扩展拿到异常时容器早关了。</p>
     */
    private static volatile String lastLogFile;

    /**
     * 与 {@link #lastLogFile} 对应的容器模块名。
     */
    private static volatile String lastModule;

    private final String module;
    private final Process process;
    private final int port;
    private final Path workDir;
    private final Path logFile;
    private final HttpClient client;

    private ContainerApp(String module, Process process, int port, Path workDir, Path logFile) {
        this.module = module;
        this.process = process;
        this.port = port;
        this.workDir = workDir;
        this.logFile = logFile;
        this.client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * 启动容器，等待其就绪。
     */
    static ContainerApp launch(String module) throws Exception {
        return launch(module, new String[0]);
    }

    /**
     * 启动容器，等待其就绪，额外传入 Spring Boot 启动参数。
     */
    static ContainerApp launch(String module, String... extraArgs) throws Exception {
        Path jar = locateJar(module);
        Path workDir = Files.createTempDirectory("sbs-e2e-" + module + "-");
        // 日志不能放在 workDir 里：close() 会把 workDir 整个删掉，
        // 那样测试失败时就读不到容器日志了。
        Path logFile = Files.createTempFile("sbs-e2e-" + module + "-", ".log");
        logFile.toFile().deleteOnExit();
        int port = freePort();

        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        List<String> command = new ArrayList<>(List.of(java, "-jar", jar.toAbsolutePath().toString(),
                "--server.port=" + port,
                "--server.address=127.0.0.1"));
        command.addAll(List.of(extraArgs));
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(workDir.toFile());
        builder.redirectErrorStream(true);
        builder.redirectOutput(logFile.toFile());

        ContainerApp app = new ContainerApp(module, builder.start(), port, workDir, logFile);
        lastLogFile = logFile.toAbsolutePath().toString();
        lastModule = module;
        try {
            app.awaitReady();
        } catch (Exception e) {
            app.close();
            throw e;
        }
        return app;
    }

    /**
     * 启动容器并期待它启动失败，用来验证"这条配置配错了，容器根本起不来"。
     *
     * <p>进程自己退出就说明启动失败了；端口开始监听说明它其实起来了
     * （配置没有想象中那么致命），这时候返回 {@code null}。</p>
     *
     * @return 容器日志全文；容器正常启动时返回 {@code null}
     */
    static String launchAndCaptureStartupFailure(String module, String... extraArgs) throws Exception {
        Path jar = locateJar(module);
        Path workDir = Files.createTempDirectory("sbs-e2e-" + module + "-");
        Path logFile = Files.createTempFile("sbs-e2e-" + module + "-", ".log");
        logFile.toFile().deleteOnExit();
        int port = freePort();

        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        List<String> command = new ArrayList<>(List.of(java, "-jar", jar.toAbsolutePath().toString(),
                "--server.port=" + port,
                "--server.address=127.0.0.1"));
        command.addAll(List.of(extraArgs));
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(workDir.toFile());
        builder.redirectErrorStream(true);
        builder.redirectOutput(logFile.toFile());

        Process process = builder.start();
        lastLogFile = logFile.toAbsolutePath().toString();
        lastModule = module;
        try {
            long deadline = System.nanoTime() + READY_TIMEOUT.toNanos();
            while (System.nanoTime() < deadline) {
                if (!process.isAlive()) {
                    return readLog(logFile);
                }
                if (isListening(port)) {
                    // 起来了 = 没有按预期失败
                    return null;
                }
                Thread.sleep(200);
            }
            return null;
        } finally {
            process.destroyForcibly();
            process.waitFor(15, TimeUnit.SECONDS);
            deleteRecursively(workDir);
        }
    }

    /**
     * 端口有没有开始监听。
     */
    private static boolean isListening(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 500);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void awaitReady() throws Exception {
        long deadline = System.nanoTime() + READY_TIMEOUT.toNanos();
        while (System.nanoTime() < deadline) {
            if (!process.isAlive()) {
                throw new IllegalStateException("容器进程已退出: " + module + "\n" + readLog());
            }
            if (responds()) {
                // 只要容器回了响应就算就绪，不看状态码：
                // 配了 server.servlet.context-path 之后 /get 永远是 404。
                return;
            }
            Thread.sleep(200);
        }
        throw new IllegalStateException("等待容器启动超时: " + module + "\n" + readLog());
    }

    /**
     * 探一下容器是不是已经能回话了。
     *
     * <p>这里刻意用裸 socket，而不是 {@link HttpClient}：HttpClient 会把连接留在连接池里
     * （keep-alive），而 Tomcat 的 {@code max-connections} 把空闲的 keep-alive 连接也算一个名额 ——
     * 夹具自己留一条连接，后面的并发测量就凭空少一个名额。
     * 请求头里带 {@code Connection: close}，服务端回完就关，夹具不留痕迹。</p>
     */
    private boolean responds() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 1_000);
            socket.setSoTimeout(3_000);
            OutputStream out = socket.getOutputStream();
            out.write(("GET /get HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            out.flush();
            return socket.getInputStream().read() >= 0;
        } catch (IOException e) {
            // 端口还没监听，继续等
            return false;
        }
    }

    HttpResponse<String> get(String path, String... headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(30)).GET();
        applyHeaders(builder, headers);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<byte[]> getBytes(String path, String... headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(30)).GET();
        applyHeaders(builder, headers);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    HttpResponse<String> post(String path, String contentType, byte[] body, String... headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(60));
        if (contentType != null) {
            builder.header("Content-Type", contentType);
        }
        applyHeaders(builder, headers);
        builder.POST(HttpRequest.BodyPublishers.ofByteArray(body));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> delete(String path, String... headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(30)).DELETE();
        applyHeaders(builder, headers);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void applyHeaders(HttpRequest.Builder builder, String[] headers) {
        for (int i = 0; i + 1 < headers.length; i += 2) {
            builder.header(headers[i], headers[i + 1]);
        }
    }

    URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    int port() {
        return port;
    }

    /**
     * 容器进程的日志全文，用于排查容器侧的异常。
     */
    String log() {
        return readLog();
    }

    /**
     * 最近一次启动的容器的日志文件路径；还没启动过容器时返回 {@code null}。
     */
    static String lastLogFile() {
        return lastLogFile;
    }

    /**
     * 最近一次启动的容器模块名；还没启动过容器时返回 {@code null}。
     */
    static String lastModule() {
        return lastModule;
    }

    /**
     * 发 SIGTERM 让容器停机，并等它退出。
     *
     * <p>用来观察优雅停机：{@code server.shutdown=graceful} 时在途请求应当先跑完，
     * 容器再退出。超时还没退出返回 {@code null}。</p>
     *
     * @return 退出码；超时仍在运行返回 {@code null}
     */
    Integer terminateAndWait(long timeoutMillis) throws InterruptedException {
        process.destroy();
        if (process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
            return process.exitValue();
        }
        return null;
    }

    /**
     * 日志里是否已经出现了某段文字，用来同步"请求已经进到容器里"这类时序。
     */
    boolean logContains(String text) {
        return readLog().contains(text);
    }

    Path workDir() {
        return workDir;
    }

    String module() {
        return module;
    }

    private String readLog() {
        return readLog(logFile);
    }

    /**
     * 读日志文件的内容。
     */
    private static String readLog(Path file) {
        try {
            return Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : "(没有日志)";
        } catch (IOException e) {
            return "(读取日志失败: " + e.getMessage() + ")";
        }
    }

    /**
     * 定位容器模块打出来的可执行 jar。
     *
     * <p>依次尝试：显式指定的应用目录 → 仓库根目录（IDE 直接跑测试时的 cwd）→
     * maven 模块目录（surefire 的默认 cwd）。</p>
     */
    private static Path locateJar(String module) {
        String version = System.getProperty("e2e.version", "0.0.1-SNAPSHOT");
        String jarName = module + "-" + version + ".jar";

        String appsDir = System.getProperty("e2e.apps.dir");
        if (appsDir != null && !appsDir.isBlank()) {
            Path candidate = Paths.get(appsDir).resolve(jarName);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }

        Path fromRoot = Paths.get(module, "target", jarName);
        if (Files.isRegularFile(fromRoot)) {
            return fromRoot;
        }

        Path fromModule = Paths.get("..", module, "target", jarName);
        if (Files.isRegularFile(fromModule)) {
            return fromModule;
        }

        throw new IllegalStateException("找不到 " + module + " 的可执行 jar: " + jarName);
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        }
    }

    private static void deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 删不掉就留给临时目录清理
                }
            });
        } catch (IOException ignored) {
            // 忽略
        }
    }

    @Override
    public void close() {
        process.destroy();
        try {
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
        deleteRecursively(workDir);
    }
}
