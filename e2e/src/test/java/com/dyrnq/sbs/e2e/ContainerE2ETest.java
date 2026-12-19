package com.dyrnq.sbs.e2e;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 针对 tomcat / jetty / undertow 三个模块的端到端测试。
 *
 * <p>测试直接启动各模块打出来的可执行 jar（和 {@code scripts/} 下的手工验证脚本跑的是同一份产物），
 * 通过真实的 HTTP 请求验证接口行为，确保三个容器的对外表现一致。</p>
 *
 * <p>可以用 {@code -De2e.container=tomcat,jetty} 只跑指定的容器，
 * CI 里按容器拆成 matrix job。</p>
 */
@ExtendWith(ContainerLogDumpExtension.class)
class ContainerE2ETest {

    private static final List<String> ALL_CONTAINERS = List.of("tomcat", "jetty", "undertow");

    /**
     * 容器之间有差异的期望值统一放在行为矩阵里，README 上那张表也由它生成。
     */
    private static final BehaviorMatrix MATRIX = BehaviorMatrix.load();

    static Stream<String> containers() {
        String selected = System.getProperty("e2e.container", System.getenv("E2E_CONTAINER"));
        List<String> selectedModules = (selected == null || selected.isBlank())
                ? ALL_CONTAINERS
                : Stream.of(selected.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();

        for (String module : selectedModules) {
            assertTrue(ALL_CONTAINERS.contains(module), "未知的容器模块: " + module);
        }
        return selectedModules.stream();
    }

    @ParameterizedTest(name = "[{0}] 容器对外行为一致")
    @MethodSource("containers")
    void containerContract(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module)) {
            List<Executable> checks = new ArrayList<>();

            // ---------- 基础接口 ----------
            HttpResponse<String> get = app.get("/get");
            checks.add(() -> assertEquals(200, get.statusCode(), "GET /get"));
            checks.add(() -> assertEquals("spring-boot/" + module,
                    get.headers().firstValue("Server").orElse(null), "Server 响应头应标识容器"));
            checks.add(() -> assertTrue(get.body().contains("\"metaData\":\"success\""),
                    "GET /get 响应体: " + get.body()));

            HttpResponse<String> hello = app.get("/hello/2048");
            checks.add(() -> assertEquals(200, hello.statusCode(), "GET /hello/2048"));
            checks.add(() -> assertEquals(2048, hello.body().length(), "GET /hello/2048 的响应体长度"));

            // ---------- 压缩 ----------
            // 实测差异（见 README 的行为矩阵）：tomcat/jetty 在 >= 2048 字节时压缩，undertow 要 > 2048
            int gzipThreshold = MATRIX.require("gzip-threshold").expectedStatus(module);
            HttpResponse<byte[]> belowThreshold = app.getBytes("/hello/" + (gzipThreshold - 1), "Accept-Encoding", "gzip");
            checks.add(() -> assertTrue(belowThreshold.headers().firstValue("Content-Encoding").isEmpty(),
                    gzipThreshold - 1 + " 字节的响应不应被压缩"));
            HttpResponse<byte[]> atThreshold = app.getBytes("/hello/" + gzipThreshold, "Accept-Encoding", "gzip");
            checks.add(() -> assertEquals("gzip",
                    atThreshold.headers().firstValue("Content-Encoding").orElse(null),
                    gzipThreshold + " 字节的响应应当被压缩"));

            // ---------- JSON ----------
            HttpResponse<String> post = app.post("/post", "application/json",
                    "{\"source\":\"e2e\",\"data\":{\"field1\":\"中文\",\"field2\":42}}".getBytes(StandardCharsets.UTF_8));
            checks.add(() -> assertEquals(200, post.statusCode(), "POST /post"));
            checks.add(() -> assertTrue(post.body().contains("\"field1\":\"中文\""), "POST /post 响应体: " + post.body()));
            checks.add(() -> assertTrue(post.body().contains("\"field2\":42"), "POST /post 响应体: " + post.body()));

            // 缺少 data 字段应当返回 400，而不是 NPE 导致的 500
            HttpResponse<String> postWithoutData = app.post("/post", "application/json",
                    "{\"source\":\"e2e\"}".getBytes(StandardCharsets.UTF_8));
            checks.add(() -> assertEquals(400, postWithoutData.statusCode(), "POST /post 缺少 data 字段"));

            // ---------- 表单 / 模型绑定 ----------
            HttpResponse<String> form = app.post("/user/add", "application/x-www-form-urlencoded; charset=UTF-8",
                    "name=中文&age=11&address=地址&phone=136999999&remark=备注".getBytes(StandardCharsets.UTF_8));
            checks.add(() -> assertEquals(200, form.statusCode(), "POST /user/add"));
            checks.add(() -> assertTrue(form.body().contains("中文"), "POST /user/add 响应体: " + form.body()));

            HttpResponse<String> body = app.post("/user/add-body", "application/json; charset=UTF-8",
                    "{\"name\":\"中文\",\"address\":\"地址\"}".getBytes(StandardCharsets.UTF_8));
            checks.add(() -> assertEquals(200, body.statusCode(), "POST /user/add-body"));
            checks.add(() -> assertTrue(body.body().contains("中文"), "POST /user/add-body 响应体: " + body.body()));

            // ---------- 转发头 ----------
            HttpResponse<String> ip = app.get("/ip",
                    "X-Forwarded-For", "203.0.113.195",
                    "X-Forwarded-Proto", "https");
            checks.add(() -> assertEquals(200, ip.statusCode(), "GET /ip"));
            checks.add(() -> assertEquals("CustomValue",
                    ip.headers().firstValue("X-Custom-Header").orElse(null), "X-Custom-Header"));
            checks.add(() -> assertEquals("203.0.113.195",
                    ip.headers().firstValue("X-Remote-Addr").orElse(null),
                    "ForwardedHeaderFilter 应当把 X-Forwarded-For 写进 remoteAddr"));
            checks.add(() -> assertEquals("https",
                    ip.headers().firstValue("X-Scheme").orElse(null),
                    "ForwardedHeaderFilter 应当把 X-Forwarded-Proto 写进 scheme"));

            // ---------- 文件上传 / 下载 / 删除 ----------
            byte[] content = "sbs-e2e-content".getBytes(StandardCharsets.UTF_8);
            Multipart upload = new Multipart().file("file", "e2e-upload.txt", content);
            HttpResponse<String> uploaded = app.post("/upload", upload.contentType(), upload.build());
            checks.add(() -> assertEquals(200, uploaded.statusCode(), "POST /upload 响应体: " + uploaded.body()));

            HttpResponse<String> files = app.get("/files");
            checks.add(() -> assertEquals(200, files.statusCode(), "GET /files"));
            checks.add(() -> assertTrue(files.body().contains("e2e-upload.txt"), "GET /files 响应体: " + files.body()));

            HttpResponse<String> download = app.get("/files/e2e-upload.txt");
            checks.add(() -> assertEquals(200, download.statusCode(), "GET /files/e2e-upload.txt"));
            checks.add(() -> assertEquals("sbs-e2e-content", download.body(), "下载到的文件内容"));

            HttpResponse<String> deleted = app.delete("/files/e2e-upload.txt");
            checks.add(() -> assertEquals(200, deleted.statusCode(), "DELETE /files/e2e-upload.txt 响应体: " + deleted.body()));

            HttpResponse<String> downloadAgain = app.get("/files/e2e-upload.txt");
            checks.add(() -> assertEquals(404, downloadAgain.statusCode(), "删除之后再下载应当返回 404"));

            // ---------- 路径穿越防护 ----------
            Multipart evil = new Multipart().file("file", "../e2e-escape.txt", content);
            HttpResponse<String> escaped = app.post("/upload", evil.contentType(), evil.build());
            checks.add(() -> assertEquals(400, escaped.statusCode(),
                    "带路径分隔符的文件名应当被拒绝，响应体: " + escaped.body()));
            Path escapedFile = app.workDir().resolve("e2e-escape.txt");
            checks.add(() -> assertFalse(Files.exists(escapedFile),
                    "路径穿越的文件不应写到 uploads/ 之外: " + escapedFile));

            // ---------- multipart part 缺失 ----------
            Multipart withoutFile = new Multipart().text("token", "my_token").text("sign", "my_sign");
            HttpResponse<String> missingFile = app.post("/upload-part", withoutFile.contentType(), withoutFile.build());
            checks.add(() -> assertEquals(400, missingFile.statusCode(),
                    "缺少 file part 时应当返回 400，响应体: " + missingFile.body()));

            // ---------- multipart part 齐全 ----------
            byte[] payload = "sbs-e2e-part-payload".getBytes(StandardCharsets.UTF_8);
            Multipart part = new Multipart()
                    .text("token", "my_token中文")
                    .text("sign", "my_sign")
                    .file("file", "e2e-part.bin", payload);
            HttpResponse<String> partRes = app.post("/upload-part", part.contentType(), part.build());
            checks.add(() -> assertEquals(200, partRes.statusCode(), "POST /upload-part 响应体: " + partRes.body()));
            checks.add(() -> assertTrue(partRes.body().contains(sha256Hex(payload)),
                    "响应里应当包含上传内容的 sha256: " + partRes.body()));

            Multipart partJson = new Multipart()
                    .json("json", "{\"token\":\"my_token中文\",\"sign\":\"my_sign\"}")
                    .file("file", "e2e-part-json.bin", payload);
            HttpResponse<String> partJsonRes = app.post("/upload-part-json", partJson.contentType(), partJson.build());
            checks.add(() -> assertEquals(200, partJsonRes.statusCode(),
                    "POST /upload-part-json 响应体: " + partJsonRes.body()));
            checks.add(() -> assertTrue(partJsonRes.body().contains("my_token中文"),
                    "响应里应当回显 json part 中的 token: " + partJsonRes.body()));

            // ---------- 请求头上限 ----------
            // 实测差异（见 README 的行为矩阵）：jetty 用 431，其余两个容器用 400
            int expectedHeaderStatus = MATRIX.require("request-header-too-large").expectedStatus(module);
            String hugeHeader = "x".repeat(64 * 1024);
            HttpResponse<String> huge = app.get("/get", "X-Huge", hugeHeader);
            checks.add(() -> assertEquals(expectedHeaderStatus, huge.statusCode(),
                    "超过 max-http-request-header-size 的请求头应当被拒绝"));

            // ---------- 上传中途断开 ----------
            // 客户端错误，三个容器都应当返回 400，而不是 500
            Multipart truncated = new Multipart().file("file", "truncated.txt",
                    "partial".getBytes(StandardCharsets.UTF_8));
            String rawResponse = RawHttp.postTruncated(app.port(), "/upload",
                    truncated.contentType(), truncated.buildPartial(), 4096);
            checks.add(() -> assertEquals(400, RawHttp.status(rawResponse),
                    "上传中途断开应当返回 400，实际响应: " + rawResponse));

            // ---------- Content-Transfer-Encoding: base64 ----------
            // 实测差异（见 README）：undertow 会解码 base64，tomcat / jetty 原样存
            byte[] plainContent = "sbs-e2e-base64".getBytes(StandardCharsets.UTF_8);
            byte[] encodedContent = Base64.getEncoder().encode(plainContent);
            Multipart base64Part = new Multipart()
                    .text("token", "my_token").text("sign", "my_sign")
                    .fileWithCte("file", "b64.bin", "application/octet-stream", "base64", encodedContent);
            HttpResponse<String> base64Res = app.post("/upload-part", base64Part.contentType(), base64Part.build());
            checks.add(() -> assertEquals(200, base64Res.statusCode(),
                    "POST /upload-part (base64 CTE) 响应体: " + base64Res.body()));
            String expectedSha = "undertow".equals(module) ? sha256Hex(plainContent) : sha256Hex(encodedContent);
            checks.add(() -> assertTrue(base64Res.body().contains(expectedSha),
                    "base64 part 落盘后的 sha256 应当是 " + expectedSha + "，实际响应: " + base64Res.body()));

            // ---------- part 头超长 ----------
            // 实测差异（见 README 的行为矩阵）：tomcat 的 part 头上限只有 512 字节，超了抛 SizeLimitExceededException，
            // 被 Spring 归一成 MaxUploadSizeExceededException → 413；jetty / undertow 不限
            Multipart bigHeader = new Multipart().fileWithBigHeader("file", "big-header.txt", 20 * 1024);
            HttpResponse<String> bigHeaderRes = app.post("/upload", bigHeader.contentType(), bigHeader.build());
            int expectedPartHeaderStatus = MATRIX.require("part-header-too-large").expectedStatus(module);
            checks.add(() -> assertEquals(expectedPartHeaderStatus, bigHeaderRes.statusCode(),
                    "part 头超过上限时的状态码，响应体: " + bigHeaderRes.body()));

            assertAll(module, checks);
        }
    }

    /**
     * 上传内容超过 {@code spring.servlet.multipart.max-file-size} 时，三个容器都应当返回 413。
     *
     * <p>单独起一个容器，把上限调小，否则默认 100MB 没法在测试里快速撞到。</p>
     */
    @ParameterizedTest(name = "[{0}] 上传超限返回 413")
    @MethodSource("containers")
    void uploadSizeLimit(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module,
                "--spring.servlet.multipart.max-file-size=1KB",
                "--spring.servlet.multipart.max-request-size=1KB")) {
            byte[] tooBig = new byte[8 * 1024];
            Arrays.fill(tooBig, (byte) 'A');
            Multipart upload = new Multipart().file("file", "too-big.txt", tooBig);
            HttpResponse<String> response = app.post("/upload", upload.contentType(), upload.build());

            org.junit.jupiter.api.Assertions.assertAll(module + " 上传超限", List.of(
                    () -> assertEquals(413, response.statusCode(),
                            "超过 max-file-size 应当返回 413，响应体: " + response.body()),
                    () -> assertTrue(response.body().contains("超过大小限制"),
                            "应当返回统一的错误提示，响应体: " + response.body())));
        }
    }

    /**
     * tomcat 的 part 头上限可以通过 {@code server.tomcat.max-part-header-size} 调大。
     *
     * <p>Tomcat 10.1.50 把默认值从 10240 字节收紧到了 512 字节，
     * 调大之后 20KB 的 part 头就能正常上传。</p>
     */
    @ParameterizedTest(name = "[{0}] part 头上限可配置")
    @MethodSource("containers")
    void partHeaderSizeLimit(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module,
                "--server.tomcat.max-part-header-size=64KB")) {
            Multipart bigHeader = new Multipart().fileWithBigHeader("file", "big-header.txt", 20 * 1024);
            HttpResponse<String> res = app.post("/upload", bigHeader.contentType(), bigHeader.build());

            org.junit.jupiter.api.Assertions.assertAll(module + " part 头上限可调", List.of(
                    () -> assertEquals(200, res.statusCode(),
                            "把 part 头上限调到 64KB 后，20KB 的 part 头应当能上传，响应体: " + res.body())));
        }
    }

    private static void assertAll(String module, List<Executable> checks) {
        org.junit.jupiter.api.Assertions.assertAll(module + " 容器端到端校验", checks);
    }

    private static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
