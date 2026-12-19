package com.dyrnq.sbs.e2e;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 原始协议层的行为：chunked、CL/TE 冲突、100-continue、h2c 协商、慢速请求。
 *
 * <p>这些场景 JDK 自带的 HttpClient 造不出来，只能走裸 socket。</p>
 */
@ExtendWith(ContainerLogDumpExtension.class)
class ProtocolE2ETest {

    private static final BehaviorMatrix MATRIX = BehaviorMatrix.load();

    private static final int TIMEOUT_MILLIS = 5_000;

    /**
     * h2c 协商用：服务器切到 HTTP/2 之后连接不会关，读响应只能靠超时兜底。
     */
    private static final int H2C_TIMEOUT_MILLIS = 2_000;

    private static final String JSON = "{\"source\":\"e2e\",\"data\":{\"field1\":\"chunked\",\"field2\":42}}";

    static Stream<String> containers() {
        return Containers.stream();
    }

    @ParameterizedTest(name = "[{0}] chunked / 100-continue / CL+TE 冲突")
    @MethodSource("containers")
    void rawProtocol(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module)) {
            List<Executable> checks = new ArrayList<>();

            // ---------- chunked 请求体 ----------
            String chunked = RawHttp.send(app.port(),
                    "POST /post HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\n"
                            + "Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n"
                            + chunkedBody(JSON, null),
                    TIMEOUT_MILLIS);
            checks.add(() -> assertEquals(MATRIX.require("chunked-body").expectedStatus(module),
                    RawHttp.status(chunked),
                    "chunked 请求体的状态码，原始响应: " + chunked));

            // ---------- chunked 请求体 + trailer ----------
            // RFC 9110 里 trailer 要客户端先声明 TE: trailers 才合法
            String withTrailer = RawHttp.send(app.port(),
                    "POST /post HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\n"
                            + "Transfer-Encoding: chunked\r\nTE: trailers\r\nConnection: close\r\n\r\n"
                            + chunkedBody(JSON, "X-Checksum: abc"),
                    TIMEOUT_MILLIS);
            checks.add(() -> assertEquals(MATRIX.require("chunked-trailers").expectedStatus(module),
                    RawHttp.status(withTrailer),
                    "带 trailer 的 chunked 请求体的状态码，原始响应: " + withTrailer));

            // ---------- Content-Length 和 Transfer-Encoding 同时出现 ----------
            // RFC 9112 规定这种请求必须拒绝，否则就是请求走私的入口
            String conflict = RawHttp.send(app.port(),
                    "POST /post HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\n"
                            + "Content-Length: 10\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n"
                            + chunkedBody(JSON, null),
                    TIMEOUT_MILLIS);
            checks.add(() -> assertEquals(MATRIX.require("cl-te-conflict").expectedStatus(module),
                    RawHttp.status(conflict),
                    "同时带 Content-Length 和 Transfer-Encoding 时的状态码，原始响应: " + conflict));

            // ---------- Expect: 100-continue ----------
            String head = "POST /post HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\n"
                    + "Content-Length: " + JSON.getBytes(StandardCharsets.UTF_8).length + "\r\n"
                    + "Expect: 100-continue\r\nConnection: close\r\n\r\n";
            String expect = RawHttp.sendExpectContinue(app.port(), head,
                    JSON.getBytes(StandardCharsets.UTF_8), TIMEOUT_MILLIS);
            checks.add(() -> assertEquals(MATRIX.require("expect-100-interim").expectedText(module),
                    RawHttp.statusLine(expect).contains(" 100 ") ? "100 Continue" : RawHttp.statusLine(expect),
                    "Expect: 100-continue 的中间响应，原始响应: " + expect));
            checks.add(() -> assertEquals(MATRIX.require("expect-100-final").expectedStatus(module),
                    RawHttp.finalStatus(expect),
                    "Expect: 100-continue 之后的最终状态码，原始响应: " + expect));

            org.junit.jupiter.api.Assertions.assertAll(module + " 原始协议", checks);
        }
    }

    /**
     * h2c 只测协商层：Tomcat 认 {@code Upgrade: h2c} 头，Jetty 也认，
     * 但 Jetty 还额外支持直接发 preface；Undertow 只认 Upgrade 头。
     */
    @ParameterizedTest(name = "[{0}] h2c 协商")
    @MethodSource("containers")
    void h2cNegotiation(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module, "--server.http2.enabled=true")) {
            List<Executable> checks = new ArrayList<>();

            // 方式一：Upgrade 头
            String upgrade = RawHttp.send(app.port(),
                    "GET /get HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: Upgrade, HTTP2-Settings\r\n"
                            + "Upgrade: h2c\r\nHTTP2-Settings: \r\n\r\n",
                    H2C_TIMEOUT_MILLIS);
            checks.add(() -> assertEquals(MATRIX.require("h2c-upgrade-status").expectedStatus(module),
                    RawHttp.status(upgrade),
                    "h2c Upgrade 协商的状态码，原始响应: " + upgrade));

            // 方式二：直接发 HTTP/2 preface
            byte[] preface = RawHttp.sendBytes(app.port(),
                    "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".getBytes(StandardCharsets.UTF_8),
                    H2C_TIMEOUT_MILLIS);
            checks.add(() -> assertEquals(MATRIX.require("h2c-preface-outcome").expectedText(module),
                    prefaceOutcome(preface),
                    "h2c preface 的结果，前 16 字节: " + hex(preface, 16)));

            org.junit.jupiter.api.Assertions.assertAll(module + " h2c 协商", checks);
        }
    }

    /**
     * 慢速请求：请求头只发一半，看容器多久掐断连接。
     *
     * <p>三个容器的超时开关是三套完全不同的属性，
     * 通用的 {@code server.connection-timeout} 对 Servlet 容器不生效。</p>
     */
    @ParameterizedTest(name = "[{0}] 慢速请求被掐断")
    @MethodSource("containers")
    void slowRequestTimeout(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module, timeoutArgument(module))) {
            long elapsed = RawHttp.sendPartiallyAndAwaitClose(app.port(),
                    "GET /get HTTP/1.1\r\nHost: 127.0.0.1\r\n", 15_000);

            org.junit.jupiter.api.Assertions.assertAll(module + " 慢速请求", List.of(
                    () -> assertTrue(elapsed >= 0,
                            "配了超时之后容器应当掐断连接，但连接一直挂着，容器日志: " + app.log()),
                    () -> assertTrue(elapsed < 10_000,
                            "容器应当在超时之后很快掐断连接，实际过了 " + elapsed + "ms")));
        }
    }

    /**
     * 各容器控制"请求读取超时"的属性。
     *
     * <p>Undertow 只能用 {@code server.undertow.options.socket.READ_TIMEOUT}：
     * {@code server.undertow.no-request-timeout} 在这个场景下不生效。</p>
     */
    private static String timeoutArgument(String module) {
        return switch (module) {
            case "tomcat" -> "--server.tomcat.connection-timeout=2s";
            case "jetty" -> "--server.jetty.connection-idle-timeout=2s";
            case "undertow" -> "--server.undertow.options.socket.READ_TIMEOUT=2000";
            default -> throw new IllegalArgumentException("未知的容器模块: " + module);
        };
    }

    /**
     * 拼一个 chunked 请求体。
     *
     * @param trailer 结束块后面带的 trailer，没有就传 {@code null}
     */
    private static String chunkedBody(String payload, String trailer) {
        int length = payload.getBytes(StandardCharsets.UTF_8).length;
        StringBuilder sb = new StringBuilder();
        sb.append(Integer.toHexString(length)).append("\r\n").append(payload).append("\r\n");
        sb.append("0\r\n");
        if (trailer != null) {
            sb.append(trailer).append("\r\n");
        }
        sb.append("\r\n");
        return sb.toString();
    }

    /**
     * preface 的结果：SETTINGS 帧 / HTTP 响应 / 什么都没有。
     */
    private static String prefaceOutcome(byte[] response) {
        if (response.length >= 9 && response[3] == 0x04) {
            // 9 字节帧头：3 字节长度 + 1 字节类型，0x04 是 SETTINGS
            return "settings";
        }
        if (response.length == 0) {
            return "(无响应)";
        }
        String text = new String(response, StandardCharsets.ISO_8859_1);
        if (text.startsWith("HTTP/1.")) {
            return "http-" + RawHttp.status(text);
        }
        return "(未知)";
    }

    private static String hex(byte[] data, int limit) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(data.length, limit); i++) {
            sb.append(String.format("%02x ", data[i]));
        }
        return sb.toString().trim();
    }
}
