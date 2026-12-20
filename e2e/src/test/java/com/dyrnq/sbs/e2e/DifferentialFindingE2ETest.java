package com.dyrnq.sbs.e2e;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 差分测试发现的差异，固化成固定断言。
 *
 * <p>{@link DifferentialE2ETest} 靠随机请求去找差异；这个类把找出来的每一条差异
 * 变成一条<b>固定的请求</b>，期望值写在 {@code behavior-matrix.yaml} 里，
 * 断言和 README 上那张表共用同一份数据。</p>
 *
 * <p>这样差分测试的角色就清楚了：它是<b>探针</b>，
 * 找到的东西由这个类<b>接手</b>，变成常规回归保护 ——
 * 差分测试哪天跑挂了，说明容器的行为变了，
 * 而具体变了什么，这个类里的固定断言会说得清清楚楚。</p>
 */
@ExtendWith(ContainerLogDumpExtension.class)
class DifferentialFindingE2ETest {

    private static final int TIMEOUT_MILLIS = 5_000;

    private static final BehaviorMatrix MATRIX = BehaviorMatrix.load();

    /** 固定 boundary —— 固定请求就得用固定 boundary，不然复现不了。 */
    private static final String BOUNDARY = "----SbsDiffBoundary";

    static Stream<String> containers() {
        return Containers.stream();
    }

    /**
     * 一条固定下来的差异。
     *
     * @param scenarioId 行为矩阵里的场景 id
     * @param request    完整的原始请求
     * @param halfClose  发完要不要只关写方向
     */
    private record Case(String scenarioId, String request, boolean halfClose) {
    }

    @ParameterizedTest(name = "[{0}] 差分测试发现的差异")
    @MethodSource("containers")
    void differentialFindings(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module)) {
            List<Executable> checks = new ArrayList<>();

            for (Case testCase : cases()) {
                byte[] raw = testCase.halfClose()
                        ? RawHttp.sendBytesAndCloseWrite(app.port(),
                                testCase.request().getBytes(StandardCharsets.UTF_8), TIMEOUT_MILLIS)
                        : RawHttp.sendBytes(app.port(),
                                testCase.request().getBytes(StandardCharsets.UTF_8), TIMEOUT_MILLIS);
                String response = new String(raw, StandardCharsets.UTF_8);
                int expected = MATRIX.require(testCase.scenarioId()).expectedStatus(module);
                int actual = RawHttp.status(response);
                checks.add(() -> assertEquals(expected, actual,
                        testCase.scenarioId() + " 的状态码，原始请求: " + testCase.request()
                                + "\n原始响应: " + response));
            }

            assertAll(module + " 差分测试发现的差异", checks);
        }
    }

    /**
     * 差分测试发现的每一条差异，配一个能原样复现的固定请求。
     */
    private static List<Case> cases() {
        List<Case> cases = new ArrayList<>();

        // ---------- 请求行 ----------
        // URI 为空：tomcat 按 HTTP/0.9 回了一段没有状态行的正文，所以记成 0
        cases.add(new Case("malformed-empty-uri",
                get(""), false));
        // 请求行里压根没写协议版本
        cases.add(new Case("malformed-no-version",
                "GET /get\r\n\r\n", false));
        cases.add(new Case("malformed-version-http2",
                getVersion("HTTP/2.0"), false));
        cases.add(new Case("malformed-version-http1.2",
                getVersion("HTTP/1.2"), false));
        cases.add(new Case("malformed-version-http0.9",
                getVersion("HTTP/0.9"), false));
        cases.add(new Case("malformed-version-garbage",
                getVersion("HTTP/x.y"), false));
        // 请求行前面多了一个空行
        cases.add(new Case("malformed-leading-blank-line",
                "\r\nGET /get HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n", false));
        // URI 超过 32KB 上限
        cases.add(new Case("uri-too-long",
                "GET /" + "u".repeat(64 * 1024) + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n", false));
        // OPTIONS *
        cases.add(new Case("options-asterisk",
                "OPTIONS * HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n", false));
        // 请求目标里带了 fragment
        cases.add(new Case("url-normalization-fragment",
                "GET /get#fragment HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n", false));

        // ---------- 请求头 ----------
        // 头名为空
        cases.add(new Case("malformed-empty-header-name",
                getWithHeader(": value"), false));
        // 头行没有冒号
        cases.add(new Case("malformed-header-no-colon",
                getWithHeader("X-No-Colon"), false));
        // 头名带尾随空格
        cases.add(new Case("malformed-header-name-trailing-space",
                getWithHeader("X-Name : value"), false));
        // Transfer-Encoding 写了两遍 chunked
        cases.add(new Case("duplicate-transfer-encoding",
                getWithBody("Transfer-Encoding: chunked, chunked", chunkedBody("abcd")), false));
        // Transfer-Encoding 写了个容器不认识的编码
        // 没有 Content-Length，服务端只能靠连接关闭才知道 body 到头了 —— 必须半关闭
        cases.add(new Case("transfer-encoding-unknown",
                getWithBody("Transfer-Encoding: gzip", "01234567"), true));
        // 头值用老式折行
        cases.add(new Case("header-obs-fold",
                getWithHeader("X-Folded: first\r\n  second"), false));

        // ---------- multipart ----------
        // boundary 参数是空的
        cases.add(new Case("multipart-empty-boundary",
                multipart("multipart/form-data; boundary=", filePart("diff-empty-boundary.txt"), "hello"), false));
        // 文件内容里藏了一整行分隔符，后面还跟着一个像样的 part 头
        cases.add(new Case("multipart-delimiter-followed-by-part-header",
                multipart("multipart/form-data; boundary=" + BOUNDARY,
                        filePart("diff-nested-delimiter.txt"),
                        "0123456789abcdef\r\n--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"x\"\r\n"),
                false));
        // Content-Length 比实际 body 长
        // 服务端会一直等着剩下的字节，得半关闭告诉它 body 到头了
        cases.add(new Case("multipart-content-length-mismatch",
                multipartWithLength("multipart/form-data; boundary=" + BOUNDARY,
                        filePart("diff-length-mismatch.txt"), "hello", 64), true));
        // part 头里有一行没有冒号
        cases.add(new Case("multipart-part-header-no-colon",
                multipart("multipart/form-data; boundary=" + BOUNDARY,
                        "Content-Disposition: form-data; name=\"file\"; filename=\"diff-no-colon.txt\"\r\n"
                                + "X-Broken-Header\r\n"
                                + "Content-Type: application/octet-stream",
                        "hello"), false));
        // multipart 的子类型不是 form-data
        cases.add(new Case("multipart-mixed-subtype",
                multipart("multipart/mixed; boundary=" + BOUNDARY,
                        filePart("diff-mixed-subtype.txt"), "hello"), false));
        // boundary 参数名大写
        cases.add(new Case("multipart-uppercase-boundary-param",
                multipart("multipart/form-data; BOUNDARY=" + BOUNDARY,
                        filePart("diff-uppercase-boundary.txt"), "hello"), false));

        return cases;
    }

    // ------------------------------------------------------------------
    // 拼请求
    // ------------------------------------------------------------------

    private static String get(String target) {
        return "GET " + target + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n";
    }

    private static String getVersion(String version) {
        return "GET /get " + version + "\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n";
    }

    private static String getWithHeader(String header) {
        return "GET /get HTTP/1.1\r\nHost: 127.0.0.1\r\n" + header + "\r\nConnection: close\r\n\r\n";
    }

    private static String getWithBody(String header, String body) {
        return "GET /get HTTP/1.1\r\nHost: 127.0.0.1\r\n" + header + "\r\nConnection: close\r\n\r\n" + body;
    }

    private static String chunkedBody(String content) {
        return Integer.toHexString(content.length()) + "\r\n" + content + "\r\n0\r\n\r\n";
    }

    /**
     * 一个文件 part 的头。
     */
    private static String filePart(String filename) {
        return "Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: application/octet-stream";
    }

    /**
     * 拼一个 multipart 请求，{@code Content-Length} 和实际长度一致。
     */
    private static String multipart(String contentType, String partHeaders, String content) {
        return multipartWithLength(contentType, partHeaders, content, 0);
    }

    /**
     * 拼一个 multipart 请求。
     *
     * @param extraBytes {@code Content-Length} 比实际长度多出来的字节数
     */
    private static String multipartWithLength(String contentType, String partHeaders, String content, int extraBytes) {
        String body = "--" + BOUNDARY + "\r\n" + partHeaders + "\r\n\r\n" + content + "\r\n"
                + "--" + BOUNDARY + "--\r\n";
        return "POST /upload-part HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + (body.length() + extraBytes) + "\r\n"
                + "Connection: close\r\n\r\n" + body;
    }
}
