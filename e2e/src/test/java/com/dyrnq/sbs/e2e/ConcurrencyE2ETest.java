package com.dyrnq.sbs.e2e;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 并发与背压。
 *
 * <p>并发是这一堆测量面里最容易在 CI 上变成"随机红"的一块，所以这里的断言只依赖
 * <b>看得见的事件</b>，不依赖时间点。几条规矩：</p>
 *
 * <ol>
 *   <li><b>只断言显式配出来的上限。</b>能用配置表达的都用命令行参数配好再测，
 *       不断言三个容器各自的默认值 —— 默认值本来就不一样，测默认值等于测实现细节。
 *       唯一测"仓库自带配置"的是 keep-alive 那一行，README 里写清楚了是哪份配置。</li>
 *   <li><b>不断言毫秒数。</b>只断言"每个请求拿到了什么结果"，
 *       等待一律有上限，超时算失败，不重试。</li>
 *   <li><b>同步靠事件，不靠 sleep。</b>并发靠客户端的栅栏对齐，
 *       "请求已经进到控制器"靠容器日志里的一行，"连接被关掉"靠读到 EOF。</li>
 *   <li><b>不断言处理顺序。</b>并发场景下只统计每个请求的结果，不比谁先谁后。</li>
 *   <li><b>拒绝了几个不写死。</b>队列满时到底拒了几个取决于机器快慢，
 *       只断言"至少拒了一个，而且被拒的连接一个字节都没收到"。</li>
 * </ol>
 */
@ExtendWith(ContainerLogDumpExtension.class)
class ConcurrencyE2ETest {

    private static final BehaviorMatrix MATRIX = BehaviorMatrix.load();

    /** 并发基线用的请求个数。 */
    private static final int CONCURRENT_REQUESTS = 32;

    /** keep-alive 探测时最多发多少个请求（用来确认"没有上限"）。 */
    private static final int KEEP_ALIVE_PROBE = 300;

    /** 背压测试里线程池配成几个线程。 */
    private static final int POOL_THREADS = 8;

    /** 背压测试里队列容量配成几。 */
    private static final int QUEUE_CAPACITY = 1;

    /** 背压测试里并发发多少个慢请求（必须大于 线程数 + 队列长度）。 */
    private static final int BACKPRESSURE_REQUESTS = 12;

    /** 背压测试里每个慢请求睡多久。 */
    private static final long BACKPRESSURE_SLOW_MILLIS = 2_000;

    /** 连接数上限测试里并发发多少个慢请求。 */
    private static final int CONNECTION_REQUESTS = 3;

    /** 连接数上限测试里每个慢请求睡多久。 */
    private static final long CONNECTION_SLOW_MILLIS = 3_000;

    /** 连接数上限配成几。 */
    private static final int MAX_CONNECTIONS = 2;

    /** 优雅停机测试里在途请求的条数。 */
    private static final int SHUTDOWN_REQUESTS = 20;

    /** 优雅停机测试里每个在途请求睡多久。 */
    private static final long SHUTDOWN_SLOW_MILLIS = 2_000;

    /** 客户端看到的两种结果：有响应、连接被掐断。 */
    private static final String RESPONSE_OK = "响应 200";

    private static final String CLOSED = "掐断";

    static Stream<String> containers() {
        return Containers.stream();
    }

    /**
     * 并发基线：32 个请求同时打过去，三个容器都该正常返回，而且响应体一模一样
     * （并发下串了数据就是 bug）。
     */
    @ParameterizedTest(name = "[{0}] 32 个并发请求全部成功")
    @MethodSource("containers")
    void concurrentRequestsAllSucceed(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module)) {
            List<HttpResponse<String>> responses = concurrentGet(app, CONCURRENT_REQUESTS, "/get");
            int expected = MATRIX.require("concurrent-requests").expectedStatus(module);
            String body = null;
            for (HttpResponse<String> response : responses) {
                assertEquals(expected, response.statusCode(),
                        module + " 的并发请求应当都返回 " + expected + "，容器日志: " + app.log());
                if (body == null) {
                    body = response.body();
                } else {
                    assertEquals(body, response.body(),
                            module + " 的并发请求响应体应当逐字节相同");
                }
            }
        }
    }

    /**
     * 同一连接上最多能连续处理几个请求。
     *
     * <p>Tomcat 有 {@code max-keep-alive-requests} 这个上限，
     * 本仓库的 tomcat 模块在 {@code tomcat/src/main/resources/application.yml} 里配成了 200；
     * Jetty 和 Undertow 没有对应的开关，连接一直能用。</p>
     */
    @ParameterizedTest(name = "[{0}] 同一连接上的请求数上限")
    @MethodSource("containers")
    void keepAliveRequestLimit(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module)) {
            int served = serveOnOneConnection(app.port(), KEEP_ALIVE_PROBE);
            String expected = MATRIX.require("keep-alive-request-limit").expectedText(module);
            if (expected.startsWith("没断")) {
                assertEquals(KEEP_ALIVE_PROBE, served,
                        module + " 不该有 keep-alive 请求数上限：探测了 " + KEEP_ALIVE_PROBE + " 个连接都还在用");
            } else {
                assertEquals(Integer.parseInt(expected), served,
                        module + " 应当在第 " + expected + " 个请求之后断开连接，容器日志: " + app.log());
            }
        }
    }

    /**
     * 线程池打满、队列只剩一个位置时，多出来的请求会怎样。
     *
     * <p>Tomcat 和 Jetty 都是直接掐断连接，客户端一个字节都收不到 ——
     * 不是 503，也不是 429。Undertow 在 Boot 里根本没有队列上限这个开关，
     * 多出来的请求只会排队等着。</p>
     */
    @ParameterizedTest(name = "[{0}] 队列满了以后多出来的请求")
    @MethodSource("containers")
    void backpressureWhenQueueIsFull(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module, poolArgs(module))) {
            List<String> outcomes = concurrentRawRequests(app, BACKPRESSURE_REQUESTS,
                    "/probe/slow?ms=" + BACKPRESSURE_SLOW_MILLIS, 60_000);

            int closed = 0;
            for (String outcome : outcomes) {
                if (outcome.equals(CLOSED)) {
                    closed++;
                } else if (!outcome.equals(RESPONSE_OK)) {
                    fail(module + " 的并发请求出现了预期外的结果: " + outcome
                            + "，全部结果: " + outcomes + "，容器日志: " + app.log());
                }
            }

            String measured = closed > 0 ? "有请求被掐断" : "全部成功";
            assertEquals(MATRIX.require("backpressure-queue-full").expectedText(module), measured,
                    module + " 的背压行为和矩阵不一致，全部结果: " + outcomes + "，容器日志: " + app.log());
        }
    }

    /**
     * 连接数上限：配成 2 以后，第 3 个连接是排队等还是照样被服务。
     *
     * <p>不靠"第 3 个请求等了多久"来判断 —— 那是拿毫秒数赌运气。
     * 改成数容器日志：每个慢请求进来都会打一行，把行首时间戳取出来，
     * 落在同一个时间窗里的行数就是控制器里同时有几个请求。</p>
     */
    @ParameterizedTest(name = "[{0}] 连接数上限之下的实际并发")
    @MethodSource("containers")
    void maxConnectionsLimitsConcurrency(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module, connectionArgs(module))) {
            List<String> outcomes = concurrentRawRequests(app, CONNECTION_REQUESTS,
                    "/probe/slow?ms=" + CONNECTION_SLOW_MILLIS, 60_000);

            // 限了连接数的话，第 3 个请求要等前面腾出位置，所以等三条日志都出现
            awaitLogCount(app, "slow probe: sleeping", CONNECTION_REQUESTS, 30_000);

            int maxConcurrent = maxConcurrentInController(app.log(), CONNECTION_SLOW_MILLIS);
            assertEquals(MATRIX.require("max-connections-concurrency").expectedCount(module), maxConcurrent,
                    module + " 同时处理的请求数应当是 "
                            + MATRIX.require("max-connections-concurrency").expectedCount(module)
                            + "，实际 " + maxConcurrent + "，容器日志: " + app.log());
            for (String outcome : outcomes) {
                assertEquals(RESPONSE_OK, outcome,
                        module + " 的请求都应当正常返回，容器日志: " + app.log());
            }
        }
    }

    /**
     * 空闲的 keep-alive 连接也占 {@code max-connections} 的名额。
     *
     * <p>先留一条用过的、然后就这么挂着的连接，再发并发慢请求 ——
     * 能同时处理的请求会少一个。这条不是理论，是踩过的坑：
     * e2e 夹具原来用 HttpClient 做就绪探测，探测完连接留在连接池里，
     * Tomcat 就凭空少一个名额，测出来的并发数从 2 掉到 1。
     * 夹具改成裸 socket + {@code Connection: close} 之后才测得准。</p>
     */
    @ParameterizedTest(name = "[{0}] 留着一条空闲连接时还能同时处理几个请求")
    @MethodSource("containers")
    void maxConnectionsCountsIdleKeepAlive(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module, connectionArgs(module));
                Socket idle = new Socket("127.0.0.1", app.port())) {
            // 这条连接先请求一次，然后就这么挂着（keep-alive，不带 Connection: close）
            idle.setSoTimeout(15_000);
            OutputStream out = idle.getOutputStream();
            out.write(("GET /probe/text/8 HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            out.flush();
            assertNotNull(RawHttp.readResponse(idle),
                    module + " 的空闲连接应当先成功请求一次，容器日志: " + app.log());

            List<String> outcomes = concurrentRawRequests(app, 2,
                    "/probe/slow?ms=" + CONNECTION_SLOW_MILLIS, 60_000);
            awaitLogCount(app, "slow probe: sleeping", 2, 30_000);

            int maxConcurrent = maxConcurrentInController(app.log(), CONNECTION_SLOW_MILLIS);
            assertEquals(MATRIX.require("max-connections-with-idle-connection").expectedCount(module),
                    maxConcurrent,
                    module + " 留了一条空闲连接，同时处理的请求数应当是 "
                            + MATRIX.require("max-connections-with-idle-connection").expectedCount(module)
                            + "，实际 " + maxConcurrent + "，容器日志: " + app.log());
            for (String outcome : outcomes) {
                assertEquals(RESPONSE_OK, outcome,
                        module + " 的请求都应当正常返回，容器日志: " + app.log());
            }
        }
    }

    /**
     * 一个只发了一半请求头的连接挂着，别人的请求还走不走得动。
     */
    @ParameterizedTest(name = "[{0}] 半截请求头挂着不影响别人")
    @MethodSource("containers")
    void halfWrittenRequestDoesNotBlockOthers(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module);
                Socket half = new Socket("127.0.0.1", app.port())) {
            half.getOutputStream().write("GET /probe/text/8 HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                    .getBytes(StandardCharsets.UTF_8));
            half.getOutputStream().flush();

            List<HttpResponse<String>> responses = concurrentGet(app, 8, "/probe/text/8");
            for (HttpResponse<String> response : responses) {
                assertEquals(MATRIX.require("half-request-other-status").expectedStatus(module),
                        response.statusCode(),
                        module + " 的正常请求不该被半截请求头拖累，容器日志: " + app.log());
            }
        }
    }

    /**
     * 优雅停机时有很多条在途请求。
     *
     * <p>比 {@code ShutdownE2ETest} 那条多一个量级：一条在途请求时
     * 三个容器的差别看不出来，20 条一起在途时才看得出谁真的会等。</p>
     */
    @ParameterizedTest(name = "[{0}] 优雅停机时 20 条在途请求都跑完")
    @MethodSource("containers")
    void gracefulShutdownCompletesManyInflightRequests(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module, "--server.shutdown=graceful")) {
            ExecutorService pool = Executors.newFixedThreadPool(SHUTDOWN_REQUESTS);
            try {
                List<Future<HttpResponse<String>>> futures = new ArrayList<>();
                for (int i = 0; i < SHUTDOWN_REQUESTS; i++) {
                    futures.add(pool.submit(() -> app.get("/probe/slow?ms=" + SHUTDOWN_SLOW_MILLIS)));
                }

                // 等 20 条请求都进到控制器，再发 SIGTERM
                awaitLogCount(app, "slow probe: sleeping", SHUTDOWN_REQUESTS, 30_000);

                Integer exitCode = app.terminateAndWait(30_000);
                assertNotNull(exitCode, module + " 应当在超时内退出，容器日志: " + app.log());

                int expected = MATRIX.require("graceful-shutdown-many-inflight").expectedStatus(module);
                for (Future<HttpResponse<String>> future : futures) {
                    HttpResponse<String> response = future.get(30, TimeUnit.SECONDS);
                    assertEquals(expected, response.statusCode(),
                            module + " 的在途请求应当都跑完，容器日志: " + app.log());
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }

    /**
     * 把线程池配小、队列配成 1，用来制造背压。
     */
    private static String[] poolArgs(String module) {
        return switch (module) {
            case "tomcat" -> new String[] {
                    "--server.tomcat.threads.max=" + POOL_THREADS,
                    "--server.tomcat.threads.min-spare=" + POOL_THREADS,
                    "--server.tomcat.threads.max-queue-capacity=" + QUEUE_CAPACITY};
            case "jetty" -> new String[] {
                    "--server.jetty.threads.max=" + POOL_THREADS,
                    "--server.jetty.threads.min=" + POOL_THREADS,
                    "--server.jetty.threads.max-queue-capacity=" + QUEUE_CAPACITY};
            default -> new String[] {"--server.undertow.threads.worker=" + POOL_THREADS};
        };
    }

    /**
     * 把连接数上限配成 2。Undertow 在 Boot 里没有这个开关。
     */
    private static String[] connectionArgs(String module) {
        return switch (module) {
            case "tomcat" -> new String[] {"--server.tomcat.max-connections=" + MAX_CONNECTIONS};
            case "jetty" -> new String[] {"--server.jetty.max-connections=" + MAX_CONNECTIONS};
            default -> new String[0];
        };
    }

    /**
     * 同时发 {@code count} 个请求，返回每个响应。
     */
    private static List<HttpResponse<String>> concurrentGet(ContainerApp app, int count, String path)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(count);
        try {
            CyclicBarrier barrier = new CyclicBarrier(count);
            List<Future<HttpResponse<String>>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                futures.add(pool.submit(() -> {
                    barrier.await(30, TimeUnit.SECONDS);
                    return app.get(path);
                }));
            }
            List<HttpResponse<String>> responses = new ArrayList<>();
            for (Future<HttpResponse<String>> future : futures) {
                responses.add(future.get(60, TimeUnit.SECONDS));
            }
            return responses;
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * 同时发 {@code count} 个慢请求，返回每个请求客户端看到的结果。
     */
    private static List<String> concurrentRawRequests(ContainerApp app, int count, String path, int timeoutMillis)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(count);
        try {
            CyclicBarrier barrier = new CyclicBarrier(count);
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                futures.add(pool.submit(() -> {
                    barrier.await(30, TimeUnit.SECONDS);
                    return rawRequest(app.port(), path, timeoutMillis);
                }));
            }
            List<String> outcomes = new ArrayList<>();
            for (Future<String> future : futures) {
                outcomes.add(future.get(timeoutMillis + 30_000, TimeUnit.MILLISECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * 在一条连接上连续发请求，返回服务端关掉连接之前处理了几个。
     *
     * <p>服务端主动断开（读到 EOF、或者下一次写失败）就返回已经处理好的个数，
     * 不当成异常 —— 这正是要测的现象。</p>
     */
    private static int serveOnOneConnection(int port, int max) throws IOException {
        int served = 0;
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(15_000);
            OutputStream out = socket.getOutputStream();
            for (int i = 1; i <= max; i++) {
                try {
                    out.write(("GET /probe/text/8 HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                            .getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } catch (IOException e) {
                    // 写的时候对端已经关了连接：上一轮就是上限
                    return served;
                }
                String response;
                try {
                    response = RawHttp.readResponse(socket);
                } catch (SocketTimeoutException e) {
                    throw new IllegalStateException("第 " + i + " 个请求读超时：服务端既没回应也没关连接");
                } catch (IOException e) {
                    // 连接被重置：服务端主动断的
                    return served;
                }
                if (response == null) {
                    return served;
                }
                served = i;
            }
        }
        return served;
    }

    /**
     * 发一个请求，返回客户端看到的结果。
     *
     * <p>结果只有三种：{@code 响应 <状态码>}、{@code 掐断}（连接被容器关掉，
     * 一个字节都没收到）、{@code 超时}。</p>
     */
    private static String rawRequest(int port, String path, int timeoutMillis) {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(timeoutMillis);
            OutputStream out = socket.getOutputStream();
            out.write(("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            out.flush();
            String response = RawHttp.readResponse(socket);
            if (response == null) {
                return CLOSED;
            }
            return "响应 " + RawHttp.status(response);
        } catch (SocketTimeoutException e) {
            return "超时";
        } catch (SocketException e) {
            String message = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
            if (message.contains("reset") || message.contains("pipe")) {
                // 连接被重置：也是容器主动掐断
                return CLOSED;
            }
            return "异常: " + e;
        } catch (IOException e) {
            return "异常: " + e;
        }
    }

    /**
     * 等容器日志里出现指定次数的某行文字。
     *
     * <p>用来同步"请求已经进到控制器"这类时序 —— 比 sleep 猜时机可靠得多。</p>
     */
    private static void awaitLogCount(ContainerApp app, String marker, int count, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (countOccurrences(app.log(), marker) >= count) {
                return;
            }
            Thread.sleep(50);
        }
        throw new IllegalStateException("等待日志里出现 " + count + " 次 \"" + marker + "\" 超时，容器日志: " + app.log());
    }

    /**
     * 从容器日志里算"控制器里最多同时有几个请求"。
     *
     * <p>每个慢请求进来都会打一行日志，把行首的时间戳取出来，
     * 落在同一个时间窗里的行数就是并发数。时间窗取慢请求的睡眠时间再减一点：
     * 睡眠至少睡满设定的时间，所以先后脚进来的两个请求不会被算成同时。</p>
     */
    private static int maxConcurrentInController(String log, long windowMillis) {
        List<Long> timestamps = logTimestamps(log, "slow probe: sleeping");
        long window = windowMillis - 200;
        int max = 0;
        for (int i = 0; i < timestamps.size(); i++) {
            int count = 0;
            for (int j = i; j < timestamps.size(); j++) {
                if (timestamps.get(j) - timestamps.get(i) >= window) {
                    break;
                }
                count++;
            }
            max = Math.max(max, count);
        }
        return max;
    }

    /**
     * 取日志里所有含指定文字的行的时间戳。
     */
    private static List<Long> logTimestamps(String log, String marker) {
        List<Long> timestamps = new ArrayList<>();
        for (String line : log.split("\r?\n")) {
            if (!line.contains(marker)) {
                continue;
            }
            String head = line.trim().split("\\s+", 2)[0];
            try {
                timestamps.add(OffsetDateTime.parse(head).toInstant().toEpochMilli());
            } catch (DateTimeParseException e) {
                // 不是预期的日志格式，跳过这一行
            }
        }
        return timestamps;
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = text.indexOf(needle);
        while (index >= 0) {
            count++;
            index = text.indexOf(needle, index + needle.length());
        }
        return count;
    }
}
