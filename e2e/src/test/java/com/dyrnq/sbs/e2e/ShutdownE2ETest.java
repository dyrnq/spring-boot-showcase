package com.dyrnq.sbs.e2e;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.net.http.HttpResponse;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 优雅停机与立即停机的差别。
 *
 * <p>{@code server.shutdown=graceful} 时在途请求应当先跑完，容器再退出；
 * {@code server.shutdown=immediate} 时容器直接停，在途请求被掐断。</p>
 *
 * <p>时序上靠 {@code /probe/slow} 的日志行做同步：等这行日志出现，
 * 说明请求已经进了控制器，正在 sleep，这时再发 SIGTERM。</p>
 */
@ExtendWith(ContainerLogDumpExtension.class)
class ShutdownE2ETest {

    private static final BehaviorMatrix MATRIX = BehaviorMatrix.load();

    /**
     * 在途请求要睡多久。停机必须等它跑完，所以这个值也决定了停机耗时。
     */
    private static final long SLOW_MILLIS = 3_000;

    /**
     * 等日志行的超时。容器启动和日志落盘都可能慢一点。
     */
    private static final long LOG_WAIT_MILLIS = 20_000;

    static Stream<String> containers() {
        return Containers.stream();
    }

    @ParameterizedTest(name = "[{0}] 优雅停机等在途请求跑完")
    @MethodSource("containers")
    void gracefulShutdownCompletesInflightRequest(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module, "--server.shutdown=graceful")) {
            Outcome outcome = startSlowRequest(app);

            // 等请求真的进到应用里，再发 SIGTERM
            awaitSlowProbeStarted(app);

            long start = System.nanoTime();
            Integer exitCode = app.terminateAndWait(30_000);
            long shutdownMillis = (System.nanoTime() - start) / 1_000_000;

            outcome.join(10_000);

            assertNotNull(exitCode, module + " 应当在超时内退出，容器日志: " + app.log());
            assertNull(outcome.error, module + " 在途请求不该报错: " + outcome.error);
            assertNotNull(outcome.response, module + " 在途请求没有拿到响应");
            assertEquals(MATRIX.require("graceful-shutdown-inflight").expectedStatus(module),
                    outcome.response.statusCode(),
                    "优雅停机时在途请求应当正常返回，容器日志: " + app.log());
            assertTrue(shutdownMillis >= SLOW_MILLIS / 2,
                    "优雅停机应当等在途请求跑完，实际只等了 " + shutdownMillis + "ms");
        }
    }

    @ParameterizedTest(name = "[{0}] 立即停机掐断在途请求")
    @MethodSource("containers")
    void immediateShutdownAbortsInflightRequest(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module, "--server.shutdown=immediate")) {
            Outcome outcome = startSlowRequest(app);

            awaitSlowProbeStarted(app);

            Integer exitCode = app.terminateAndWait(30_000);

            outcome.join(10_000);

            assertNotNull(exitCode, module + " 应当在超时内退出，容器日志: " + app.log());
            assertEquals(MATRIX.require("immediate-shutdown-inflight").expectedStatus(module),
                    outcome.statusOrZero(),
                    "立即停机时在途请求不该正常返回，容器日志: " + app.log());
        }
    }

    /**
     * 在后台发一个慢请求，结果放到 {@link Outcome} 里。
     */
    private static Outcome startSlowRequest(ContainerApp app) {
        Outcome outcome = new Outcome();
        Thread thread = new Thread(() -> {
            try {
                outcome.response = app.get("/probe/slow?ms=" + SLOW_MILLIS);
            } catch (Throwable t) {
                outcome.error = t;
            }
        }, "slow-probe");
        thread.setDaemon(true);
        thread.start();
        return outcome;
    }

    /**
     * 等 {@code /probe/slow} 的日志行出现，说明请求已经进到控制器了。
     */
    private static void awaitSlowProbeStarted(ContainerApp app) throws InterruptedException {
        long deadline = System.nanoTime() + LOG_WAIT_MILLIS * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (app.logContains("slow probe: sleeping")) {
                return;
            }
            Thread.sleep(50);
        }
        throw new IllegalStateException("等待 /probe/slow 的日志超时，容器日志: " + app.log());
    }

    /**
     * 慢请求的结果。
     */
    private static final class Outcome {

        private volatile HttpResponse<String> response;
        private volatile Throwable error;

        void join(long timeoutMillis) throws InterruptedException {
            // 请求线程是 daemon 的，等它自己结束就行
            long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
            while ((response == null && error == null) && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
        }

        /**
         * 成功就返回状态码，失败返回 0。
         */
        int statusOrZero() {
            return response == null ? 0 : response.statusCode();
        }
    }
}
