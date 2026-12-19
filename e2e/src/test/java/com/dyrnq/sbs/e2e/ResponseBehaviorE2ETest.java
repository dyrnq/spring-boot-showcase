package com.dyrnq.sbs.e2e;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 响应层面的容器差异：压缩、缓存协商、错误响应体。
 *
 * <p>这几项测的是"容器把响应发出去"这一段，和应用自己的业务逻辑无关。</p>
 */
@ExtendWith(ContainerLogDumpExtension.class)
class ResponseBehaviorE2ETest {

    private static final BehaviorMatrix MATRIX = BehaviorMatrix.load();

    static Stream<String> containers() {
        return Containers.stream();
    }

    @ParameterizedTest(name = "[{0}] 响应行为")
    @MethodSource("containers")
    void responseBehavior(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module)) {
            List<Executable> checks = new ArrayList<>();

            // ---------- 压缩：mime-types 决定哪些响应会被压 ----------
            // server.compression.mime-types 的默认白名单里有 application/json 和 text/plain，
            // 但没有 application/octet-stream。三个容器各自怎么落地这张白名单，要实测。
            HttpResponse<byte[]> json = app.getBytes("/hello/4096", "Accept-Encoding", "gzip");
            checks.add(() -> assertEquals(MATRIX.require("compress-json").expectedBoolean(module),
                    isGzipped(json), "application/json 响应是否被压缩，响应头: " + json.headers()));

            HttpResponse<byte[]> text = app.getBytes("/probe/text/4096", "Accept-Encoding", "gzip");
            checks.add(() -> assertEquals(MATRIX.require("compress-text").expectedBoolean(module),
                    isGzipped(text), "text/plain 响应是否被压缩，响应头: " + text.headers()));

            HttpResponse<byte[]> binary = app.getBytes("/probe/binary/4096", "Accept-Encoding", "gzip");
            checks.add(() -> assertEquals(MATRIX.require("compress-binary").expectedBoolean(module),
                    isGzipped(binary), "application/octet-stream 响应是否被压缩，响应头: " + binary.headers()));

            // 不带 Accept-Encoding 就不该压
            HttpResponse<byte[]> noAccept = app.getBytes("/hello/4096");
            checks.add(() -> assertEquals(false, isGzipped(noAccept),
                    "客户端没声明 Accept-Encoding 时不该压缩，响应头: " + noAccept.headers()));

            // 压缩响应怎么分帧：jetty 压完再发（带 Content-Length），
            // tomcat / undertow 边压边发（用 chunked）
            checks.add(() -> assertEquals(MATRIX.require("compressed-response-framing").expectedText(module),
                    framing(json), "压缩响应的分帧方式，响应头: " + json.headers()));

            // Vary 头：告诉缓存这个响应随 Accept-Encoding 变化
            checks.add(() -> assertEquals(MATRIX.require("vary-header").expectedText(module),
                    json.headers().firstValue("Vary").orElse("(没有)"),
                    "压缩响应的 Vary 头，响应头: " + json.headers()));

            // ---------- 条件请求 ----------
            HttpResponse<byte[]> first = app.getBytes("/probe/etag/1024");
            String etag = first.headers().firstValue("ETag").orElse(null);
            checks.add(() -> assertEquals(200, first.statusCode(), "首次请求应当返回 200"));
            checks.add(() -> assertTrue(etag != null && !etag.isBlank(),
                    "应当返回 ETag 头，响应头: " + first.headers()));

            HttpResponse<byte[]> notModified = app.getBytes("/probe/etag/1024", "If-None-Match", etag);
            checks.add(() -> assertEquals(MATRIX.require("conditional-304").expectedStatus(module),
                    notModified.statusCode(), "If-None-Match 命中时的状态码，响应头: " + notModified.headers()));

            HttpResponse<byte[]> notModifiedByDate = app.getBytes("/probe/etag/1024",
                    "If-Modified-Since", "Sun, 06 Nov 2094 08:49:37 GMT");
            checks.add(() -> assertEquals(MATRIX.require("conditional-304").expectedStatus(module),
                    notModifiedByDate.statusCode(),
                    "If-Modified-Since 命中时的状态码，响应头: " + notModifiedByDate.headers()));

            // 304 里容器还会不会补 Content-Length：这是容器层面的差异
            checks.add(() -> assertEquals(MATRIX.require("not-modified-content-length").expectedBoolean(module),
                    notModified.headers().firstValue("Content-Length").isPresent(),
                    "304 响应是否带 Content-Length 头，响应头: " + notModified.headers()));

            // ---------- 应用返回的错误响应体 ----------
            // 这几个错误是应用自己抛的（@ResponseStatus），容器只是把响应发出去
            HttpResponse<String> badRequest = app.post("/post", "application/json",
                    "{\"source\":\"e2e\"}".getBytes(StandardCharsets.UTF_8));
            checks.add(() -> assertEquals(400, badRequest.statusCode(), "缺少 data 字段应当返回 400"));
            checks.add(() -> assertTrue(badRequest.body().contains("\"status\":400"),
                    "400 的响应体应当是 Spring 的错误 JSON，响应体: " + badRequest.body()));

            HttpResponse<String> notFound = app.get("/files/no-such-file.txt");
            checks.add(() -> assertEquals(404, notFound.statusCode(), "下载不存在的文件应当返回 404"));

            // 没有映射到任何 handler 的路径，走的是容器错误转发 + Spring 的错误页
            HttpResponse<String> unmapped = app.get("/no-such-endpoint");
            checks.add(() -> assertEquals(MATRIX.require("unmapped-path-status").expectedStatus(module),
                    unmapped.statusCode(), "未映射路径的状态码，响应体: " + unmapped.body()));
            checks.add(() -> assertEquals(MATRIX.require("unmapped-path-content-type").expectedText(module),
                    unmapped.headers().firstValue("Content-Type").orElse("(没有 Content-Type)"),
                    "未映射路径的响应 Content-Type，响应体: " + unmapped.body()));

            org.junit.jupiter.api.Assertions.assertAll(module + " 响应行为", checks);
        }
    }

    private static boolean isGzipped(HttpResponse<?> response) {
        return response.headers().firstValue("Content-Encoding")
                .map(value -> value.toLowerCase(Locale.ROOT).contains("gzip"))
                .orElse(false);
    }

    /**
     * 响应体是怎么分帧发出去的。
     */
    private static String framing(HttpResponse<?> response) {
        if (response.headers().firstValue("Transfer-Encoding").isPresent()) {
            return "chunked";
        }
        if (response.headers().firstValue("Content-Length").isPresent()) {
            return "content-length";
        }
        return "(都没有)";
    }
}
