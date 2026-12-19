package com.dyrnq.sbs.e2e;

import com.dyrnq.sbs.httpclient.HttpClient5MultipartClient;
import com.dyrnq.sbs.multipart.MultipartResponse;
import com.dyrnq.sbs.okhttp.OkHttpMultipartClient;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 客户端 × 容器矩阵。
 *
 * <p>同一个 multipart 请求分别用 Apache HttpClient 5 和 OkHttp 发出去，
 * 看三个容器解析出来的结果一不一样。</p>
 *
 * <p>两个客户端的请求构造方式并不一样：HttpClient 5 给文本字段标了
 * {@code Content-Type: text/plain; charset=UTF-8}，OkHttp 干脆不带 {@code Content-Type}，
 * 服务端按什么字符集解码就会分出高下。</p>
 *
 * <p>按容器参数化：每个容器起一次进程，两个客户端都在这个进程上跑。</p>
 */
@ExtendWith(ContainerLogDumpExtension.class)
class ClientMatrixE2ETest {

    private static final BehaviorMatrix MATRIX = BehaviorMatrix.load();

    /**
     * 上传文件的固定名字，让响应体在三个容器之间可比。
     */
    private static final String FILE_NAME = "client-matrix.bin";

    private static final byte[] PAYLOAD = "客户端 × 容器矩阵 payload".getBytes(StandardCharsets.UTF_8);

    /**
     * {@code /upload-part} 的响应体：
     * {@code 上传成功: <文件名>, Token: <token>, Sign: <sign>, sha256Hex: <摘要>\n}。
     */
    private static final Pattern UPLOAD_PART =
            Pattern.compile("上传成功: (.*), Token: (.*), Sign: (.*), sha256Hex: ([0-9a-f]+)");

    static Stream<String> containers() {
        return Containers.stream();
    }

    @ParameterizedTest(name = "[{0}] 客户端 × 容器矩阵")
    @MethodSource("containers")
    void clientMatrix(String module) throws Exception {
        Path dir = Files.createTempDirectory("sbs-client-matrix-");
        try (ContainerApp app = ContainerApp.launch(module)) {
            Path file = dir.resolve(FILE_NAME);
            Files.write(file, PAYLOAD);

            Map<String, String> textFields = new LinkedHashMap<>();
            textFields.put("token", "my_token中文");
            textFields.put("sign", "my_sign");

            URI uri = app.uri("/upload-part");
            MultipartResponse httpClient5 = HttpClient5MultipartClient.postMultipart(uri, "file", file, textFields);
            MultipartResponse okHttp = OkHttpMultipartClient.postMultipart(uri, "file", file, textFields);

            List<Executable> checks = new ArrayList<>();

            // ---------- 状态码 ----------
            checks.add(() -> assertEquals(
                    MATRIX.require("client-httpclient5-status").expectedStatus(module),
                    httpClient5.status(),
                    "HttpClient 5 上传时的状态码，原始响应: " + httpClient5.body()));
            checks.add(() -> assertEquals(
                    MATRIX.require("client-okhttp-status").expectedStatus(module),
                    okHttp.status(),
                    "OkHttp 上传时的状态码，原始响应: " + okHttp.body()));

            // ---------- 服务端解出来的文本字段 ----------
            String httpClient5Token = token(httpClient5.body());
            String okHttpToken = token(okHttp.body());
            checks.add(() -> assertEquals(
                    MATRIX.require("client-httpclient5-token").expectedText(module),
                    httpClient5Token,
                    "HttpClient 5 的 token 字段解出来的值，原始响应: " + httpClient5.body()));
            checks.add(() -> assertEquals(
                    MATRIX.require("client-okhttp-token").expectedText(module),
                    okHttpToken,
                    "OkHttp 的 token 字段解出来的值，原始响应: " + okHttp.body()));

            // ---------- 二进制部分有没有原样落盘 ----------
            String expectedHash = sha256(PAYLOAD);
            checks.add(() -> assertEquals(
                    expectedHash, sha256(httpClient5.body()),
                    "HttpClient 5 上传后服务端算出来的 sha256，原始响应: " + httpClient5.body()));
            checks.add(() -> assertEquals(
                    expectedHash, sha256(okHttp.body()),
                    "OkHttp 上传后服务端算出来的 sha256，原始响应: " + okHttp.body()));

            byte[] stored = app.getBytes("/files/" + FILE_NAME).body();
            checks.add(() -> assertArrayEquals(PAYLOAD, stored,
                    "落盘的文件内容和发过去的字节不一致"));

            // ---------- 两个客户端的响应体一不一样 ----------
            checks.add(() -> assertEquals(
                    MATRIX.require("client-bodies-identical").expectedBoolean(module),
                    httpClient5.body().equals(okHttp.body()),
                    "两个客户端的响应体是否完全一致，HttpClient 5: " + httpClient5.body()
                            + " / OkHttp: " + okHttp.body()));

            org.junit.jupiter.api.Assertions.assertAll(module + " 客户端 × 容器矩阵", checks);
        } finally {
            deleteRecursively(dir);
        }
    }

    /**
     * 报文层面两个客户端差在哪。
     *
     * <p>结果一致不代表发出去的报文一致：HttpClient 5 给文本字段标了
     * {@code Content-Type: text/plain; charset=UTF-8}，OkHttp 不带这个头。
     * 服务端两边都按 UTF-8 解，所以结果才一样 —— 这个结论得靠抓包才能说清楚。</p>
     *
     * <p>这一项和容器无关，只跑一次。</p>
     */
    @org.junit.jupiter.api.Test
    void clientWireFormat() throws Exception {
        Path dir = Files.createTempDirectory("sbs-client-wire-");
        try {
            Path file = dir.resolve(FILE_NAME);
            Files.write(file, PAYLOAD);

            Map<String, String> textFields = new LinkedHashMap<>();
            textFields.put("token", "my_token中文");
            textFields.put("sign", "my_sign");

            RequestCapture.Captured httpClient5 = RequestCapture.capture(
                    uri -> HttpClient5MultipartClient.postMultipart(uri, "file", file, textFields));
            RequestCapture.Captured okHttp = RequestCapture.capture(
                    uri -> OkHttpMultipartClient.postMultipart(uri, "file", file, textFields));

            List<Executable> checks = new ArrayList<>();

            // 文本 part 带的 Content-Type：这是两个客户端唯一实质性的报文差异
            checks.add(() -> assertEquals(
                    MATRIX.require("client-httpclient5-part-content-type").expectedText("tomcat"),
                    partContentType(httpClient5.body()),
                    "HttpClient 5 的文本 part 带的 Content-Type，请求体: " + httpClient5.body()));
            checks.add(() -> assertEquals(
                    MATRIX.require("client-okhttp-part-content-type").expectedText("tomcat"),
                    partContentType(okHttp.body()),
                    "OkHttp 的文本 part 带的 Content-Type，请求体: " + okHttp.body()));

            // 文件 part 两家都带 application/octet-stream
            checks.add(() -> assertEquals(
                    MATRIX.require("client-httpclient5-file-content-type").expectedText("tomcat"),
                    fileContentType(httpClient5.body()),
                    "HttpClient 5 的文件 part 带的 Content-Type，请求体: " + httpClient5.body()));
            checks.add(() -> assertEquals(
                    MATRIX.require("client-okhttp-file-content-type").expectedText("tomcat"),
                    fileContentType(okHttp.body()),
                    "OkHttp 的文件 part 带的 Content-Type，请求体: " + okHttp.body()));

            // 请求体怎么分帧
            checks.add(() -> assertEquals(
                    MATRIX.require("client-httpclient5-framing").expectedText("tomcat"),
                    framing(httpClient5),
                    "HttpClient 5 的请求体怎么分帧，请求头: " + httpClient5.head()));
            checks.add(() -> assertEquals(
                    MATRIX.require("client-okhttp-framing").expectedText("tomcat"),
                    framing(okHttp),
                    "OkHttp 的请求体怎么分帧，请求头: " + okHttp.head()));

            // 请求的 Content-Type 长什么样
            checks.add(() -> assertEquals(
                    MATRIX.require("client-httpclient5-content-type").expectedText("tomcat"),
                    contentType(httpClient5),
                    "HttpClient 5 发的 Content-Type，请求头: " + httpClient5.head()));
            checks.add(() -> assertEquals(
                    MATRIX.require("client-okhttp-content-type").expectedText("tomcat"),
                    contentType(okHttp),
                    "OkHttp 发的 Content-Type，请求头: " + okHttp.head()));

            org.junit.jupiter.api.Assertions.assertAll("客户端报文格式", checks);
        } finally {
            deleteRecursively(dir);
        }
    }

    /**
     * 请求的 {@code Content-Type} 头，把随机 UUID 换成占位符。
     */
    private static String contentType(RequestCapture.Captured captured) {
        String contentType = captured.header("Content-Type");
        if (contentType == null) {
            return "(没有)";
        }
        return contentType.replaceAll(
                "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}", "<uuid>");
    }

    /**
     * 从请求体里找文本 part 带的 {@code Content-Type}。
     *
     * <p>multipart 里每个 part 都是「头 + 空行 + 内容」，
     * 这里找第一个不带 {@code filename} 的 part 的 {@code Content-Type}。</p>
     */
    private static String partContentType(String body) {
        for (String part : body.split("--")) {
            if (part.contains("name=\"token\"")) {
                return contentTypeOf(part);
            }
        }
        return "(没有)";
    }

    /**
     * 从请求体里找文件 part 带的 {@code Content-Type}。
     */
    private static String fileContentType(String body) {
        for (String part : body.split("--")) {
            if (part.contains("filename=")) {
                return contentTypeOf(part);
            }
        }
        return "(没有)";
    }

    /**
     * 取一个 part 的 {@code Content-Type}；没有这个头时返回 {@code (没有)}。
     */
    private static String contentTypeOf(String part) {
        for (String line : part.split("\r\n")) {
            int colon = line.indexOf(':');
            if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase("content-type")) {
                return line.substring(colon + 1).trim();
            }
        }
        return "(没有)";
    }

    /**
     * 请求体是按 {@code Content-Length} 发的还是按 {@code Transfer-Encoding: chunked} 发的。
     */
    private static String framing(RequestCapture.Captured captured) {
        String transferEncoding = captured.header("Transfer-Encoding");
        if (transferEncoding != null) {
            return transferEncoding;
        }
        String contentLength = captured.header("Content-Length");
        return contentLength == null ? "(没有)" : "content-length";
    }

    /**
     * 从 {@code /upload-part} 的响应体里取回解出来的 token。
     */
    private static String token(String body) {
        Matcher matcher = UPLOAD_PART.matcher(body);
        return matcher.find() ? matcher.group(2) : body;
    }

    /**
     * 从 {@code /upload-part} 的响应体里取回服务端算出来的 sha256。
     */
    private static String sha256(String body) {
        Matcher matcher = UPLOAD_PART.matcher(body);
        return matcher.find() ? matcher.group(4) : "";
    }

    private static String sha256(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static void deleteRecursively(Path root) {
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception ignored) {
                    // 删不掉就留给临时目录清理
                }
            });
        } catch (Exception ignored) {
            // 忽略
        }
    }
}
