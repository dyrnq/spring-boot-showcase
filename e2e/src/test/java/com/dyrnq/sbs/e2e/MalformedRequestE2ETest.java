package com.dyrnq.sbs.e2e;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 畸形请求和 URL 规范化的容器差异。
 *
 * <p>这些请求 JDK 自带的 HttpClient 造不出来，只能走裸 socket。
 * 关注两件事：容器自己怎么判（状态码），以及它把 URL 规范化成什么样再交给应用。</p>
 */
@ExtendWith(ContainerLogDumpExtension.class)
class MalformedRequestE2ETest {

    private static final int TIMEOUT_MILLIS = 5_000;

    private static final BehaviorMatrix MATRIX = BehaviorMatrix.load();

    static Stream<String> containers() {
        return Containers.stream();
    }

    @ParameterizedTest(name = "[{0}] 畸形请求与 URL 规范化")
    @MethodSource("containers")
    void malformedRequests(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module)) {
            List<Executable> checks = new ArrayList<>();

            // ---------- 畸形请求 ----------
            // HTTP/1.1 规定必须带 Host 头
            String noHost = RawHttp.send(app.port(),
                    "GET /get HTTP/1.1\r\nConnection: close\r\n\r\n", TIMEOUT_MILLIS);
            checks.add(() -> assertEquals(MATRIX.require("malformed-no-host").expectedStatus(module),
                    RawHttp.status(noHost), "缺少 Host 头时的状态码，原始响应: " + noHost));

            // 请求行里有三个 token，不符合 RFC 9112
            String badRequestLine = RawHttp.send(app.port(),
                    "GET /get HTTP/1.1 junk\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n", TIMEOUT_MILLIS);
            checks.add(() -> assertEquals(MATRIX.require("malformed-request-line").expectedStatus(module),
                    RawHttp.status(badRequestLine), "非法请求行时的状态码，原始响应: " + badRequestLine));

            // 头名里有空格
            String badHeaderName = RawHttp.send(app.port(),
                    "GET /get HTTP/1.1\r\nHost: 127.0.0.1\r\nBad Header: x\r\nConnection: close\r\n\r\n", TIMEOUT_MILLIS);
            checks.add(() -> assertEquals(MATRIX.require("malformed-header-name").expectedStatus(module),
                    RawHttp.status(badHeaderName), "非法头名时的状态码，原始响应: " + badHeaderName));

            // URI 16KB：比 32KB 的请求头上限小，单独看有没有 URI 长度限制
            String longUri = RawHttp.send(app.port(),
                    "GET /get?x=" + "a".repeat(16 * 1024) + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n",
                    TIMEOUT_MILLIS);
            checks.add(() -> assertEquals(MATRIX.require("malformed-long-uri").expectedStatus(module),
                    RawHttp.status(longUri), "16KB 的 URI 时的状态码，原始响应: " + longUri));

            // ---------- URL 规范化 ----------
            // 这些编码能不能绕过应用层的路径检查，取决于容器什么时候解码、什么时候归一化
            Map<String, String> targets = new LinkedHashMap<>();
            targets.put("url-normalization-double-slash", "//get");
            targets.put("url-normalization-dot-segment", "/a/../get");
            targets.put("url-normalization-encoded-dot", "/%2e%2e/get");
            targets.put("url-normalization-encoded-dot-single", "/%2e/get");
            targets.put("url-normalization-jsessionid", "/get;jsessionid=abc");
            targets.put("url-normalization-backslash", "/get\\");
            targets.put("url-normalization-dot-file", "/files/%2e");
            targets.put("url-normalization-encoded-slash", "/files/..%2f..%2fetc%2fpasswd");

            for (Map.Entry<String, String> entry : targets.entrySet()) {
                String scenarioId = entry.getKey();
                String target = entry.getValue();
                String response = RawHttp.send(app.port(),
                        "GET " + target + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n", TIMEOUT_MILLIS);
                checks.add(() -> assertEquals(MATRIX.require(scenarioId).expectedStatus(module),
                        RawHttp.status(response),
                        "请求 " + target + " 的状态码，原始响应: " + response));
            }

            // %2e 会被解成 "."，指向 uploads 目录本身。
            // 修之前 DELETE 这一条会把整个 uploads 目录删掉，见 issue #7。
            String deleteDot = RawHttp.send(app.port(),
                    "DELETE /files/%2e HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n", TIMEOUT_MILLIS);
            checks.add(() -> assertEquals(MATRIX.require("url-normalization-dot-file-delete").expectedStatus(module),
                    RawHttp.status(deleteDot),
                    "删除 /files/%2e 的状态码，原始响应: " + deleteDot));

            org.junit.jupiter.api.Assertions.assertAll(module + " 畸形请求与 URL 规范化", checks);
        }
    }
}
