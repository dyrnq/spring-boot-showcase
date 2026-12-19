package com.dyrnq.sbs.e2e;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * multipart 边界场景。
 *
 * <p>覆盖五类容易出问题的写法：boundary 的引号与出现在内容里、空 part 与 part 顺序、
 * 缺结束 boundary、RFC 5987 的 {@code filename*=}、
 * 以及重复 {@code Content-Disposition} / 缺 {@code Content-Type} / 头名大小写 /
 * {@code Content-Encoding: gzip}。</p>
 *
 * <p>每个容器只起一次，全部检查在同一个容器进程里跑完。</p>
 */
@ExtendWith(ContainerLogDumpExtension.class)
class MultipartEdgeCaseE2ETest {

    private static final BehaviorMatrix MATRIX = BehaviorMatrix.load();

    private static final byte[] PAYLOAD = "hello-sbs".getBytes(StandardCharsets.UTF_8);

    /**
     * 从上传成功的响应里取出容器认定的文件名。
     *
     * <p>响应体形如 {@code {"message":"Uploaded the file successfully: dup.txt"}}。</p>
     */
    private static final Pattern UPLOADED_NAME =
            Pattern.compile("\"message\":\"Uploaded the file successfully: (.*)\"}");

    static Stream<String> containers() {
        return Containers.stream();
    }

    @ParameterizedTest(name = "[{0}] multipart 边界场景")
    @MethodSource("containers")
    void multipartEdgeCases(String module) throws Exception {
        try (ContainerApp app = ContainerApp.launch(module)) {
            List<Executable> checks = new ArrayList<>();

            // ---------- boundary 的写法 ----------
            Multipart unquoted = new Multipart().file("file", "bnd-plain.txt", PAYLOAD);
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-boundary-unquoted").expectedStatus(module),
                    post(app, unquoted.contentType(), unquoted.build()).statusCode(),
                    "boundary 不带引号时的状态码"));

            // body 不变，只把 Content-Type 里的 boundary 加上引号
            Multipart quoted = new Multipart().file("file", "bnd-quoted.txt", PAYLOAD);
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-boundary-quoted").expectedStatus(module),
                    post(app, quoted.contentTypeQuoted(), quoted.build()).statusCode(),
                    "boundary 带引号时的状态码"));

            // ---------- boundary 出现在文件内容里 ----------
            Multipart inside = new Multipart();
            byte[] withBoundary = ("before--" + inside.boundary() + "--after")
                    .getBytes(StandardCharsets.UTF_8);
            inside.file("file", "inside.txt", withBoundary);
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-boundary-in-content").expectedStatus(module),
                    post(app, inside.contentType(), inside.build()).statusCode(),
                    "文件内容里含 boundary 字符串时的状态码"));

            // 内容里含完整的分隔符，容器会当成新的 part 开始
            Multipart delimiter = new Multipart();
            byte[] withDelimiter = ("before\r\n--" + delimiter.boundary() + "\r\nafter")
                    .getBytes(StandardCharsets.UTF_8);
            delimiter.file("file", "delimiter.txt", withDelimiter);
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-boundary-delimiter-in-content").expectedStatus(module),
                    post(app, delimiter.contentType(), delimiter.build()).statusCode(),
                    "文件内容里含完整分隔符时的状态码"));

            // ---------- 空 part 与 part 顺序 ----------
            Multipart empty = new Multipart().file("file", "empty.txt", new byte[0]);
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-empty-file-part").expectedStatus(module),
                    post(app, empty.contentType(), empty.build()).statusCode(),
                    "空文件 part 时的状态码"));

            Multipart fieldFirst = new Multipart()
                    .text("token", "tok")
                    .file("file", "ordA.txt", PAYLOAD);
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-part-order-field-first").expectedStatus(module),
                    post(app, fieldFirst.contentType(), fieldFirst.build()).statusCode(),
                    "字段 part 在前、文件 part 在后时的状态码"));

            Multipart fileFirst = new Multipart()
                    .file("file", "ordB.txt", PAYLOAD)
                    .text("token", "tok");
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-part-order-file-first").expectedStatus(module),
                    post(app, fileFirst.contentType(), fileFirst.build()).statusCode(),
                    "文件 part 在前、字段 part 在后时的状态码"));

            // ---------- 缺结束 boundary ----------
            Multipart truncated = new Multipart().file("file", "truncated.txt", PAYLOAD);
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-missing-closing-boundary").expectedStatus(module),
                    post(app, truncated.contentType(), truncated.buildPartial()).statusCode(),
                    "缺结束 boundary 时的状态码"));

            // ---------- RFC 5987 的 filename*= ----------
            Multipart star = new Multipart().fileWithFilenameStar("file", "中文名.txt", PAYLOAD);
            var starResponse = post(app, star.contentType(), star.build());
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-filename-star").expectedStatus(module),
                    starResponse.statusCode(), "用 filename*= 传文件名时的状态码"));
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-filename-star-decoded").expectedText(module),
                    uploadedName(starResponse.body()),
                    "filename*= 解出来的文件名，原始响应: " + starResponse.body()));

            // ---------- 重复 Content-Disposition ----------
            Multipart duplicate = new Multipart().fileWithDuplicateDisposition("file", "dup.txt", PAYLOAD);
            var duplicateResponse = post(app, duplicate.contentType(), duplicate.build());
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-duplicate-disposition-filename").expectedText(module),
                    uploadedName(duplicateResponse.body()),
                    "重复 Content-Disposition 时选中的文件名，原始响应: " + duplicateResponse.body()));

            // ---------- 缺 Content-Type ----------
            Multipart noType = new Multipart().fileWithoutContentType("file", "noct.txt", PAYLOAD);
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-missing-content-type").expectedStatus(module),
                    post(app, noType.contentType(), noType.build()).statusCode(),
                    "part 缺 Content-Type 时的状态码"));

            // ---------- part 头名小写 ----------
            Multipart lower = new Multipart().fileWithLowerCaseHeaders("file", "lower.txt", PAYLOAD);
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-lower-case-headers").expectedStatus(module),
                    post(app, lower.contentType(), lower.build()).statusCode(),
                    "part 头名小写时的状态码"));

            // ---------- Content-Encoding: gzip ----------
            byte[] gzipped = gzip(PAYLOAD);
            Multipart encoded = new Multipart()
                    .fileWithContentEncoding("file", "gz.bin", "gzip", gzipped);
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-content-encoding-gzip").expectedStatus(module),
                    post(app, encoded.contentType(), encoded.build()).statusCode(),
                    "part 带 Content-Encoding: gzip 时的状态码"));

            // 容器到底把 part 解压了还是原样存盘
            byte[] stored = app.getBytes("/files/gz.bin").body();
            boolean decoded = sha256(stored).equals(sha256(PAYLOAD));
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-content-encoding-decoded").expectedBoolean(module),
                    decoded, "gzip 的 part 落盘后有没有被解压，落盘内容 sha256: " + sha256(stored)));

            // ---------- 重复上传同名文件 ----------
            // /upload 走的是 save()，拷贝时不覆盖同名文件，第二次会撞上 FileAlreadyExistsException
            Multipart sameName = new Multipart().file("file", "same.txt", PAYLOAD);
            var firstUpload = post(app, sameName.contentType(), sameName.build());
            Multipart sameNameAgain = new Multipart().file("file", "same.txt", PAYLOAD);
            var secondUpload = post(app, sameNameAgain.contentType(), sameNameAgain.build());
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-duplicate-filename-first").expectedStatus(module),
                    firstUpload.statusCode(), "第一次上传同名文件时的状态码"));
            checks.add(() -> assertEquals(
                    MATRIX.require("multipart-duplicate-filename-second").expectedStatus(module),
                    secondUpload.statusCode(),
                    "重复上传同名文件时的状态码，原始响应: " + secondUpload.body()));

            org.junit.jupiter.api.Assertions.assertAll(module + " multipart 边界场景", checks);
        }
    }

    /**
     * 发一个 multipart 请求。
     */
    private static java.net.http.HttpResponse<String> post(ContainerApp app, String contentType, byte[] body)
            throws Exception {
        return app.post("/upload", contentType, body);
    }

    /**
     * 从响应体里取出容器认定的文件名。
     */
    private static String uploadedName(String responseBody) {
        Matcher matcher = UPLOADED_NAME.matcher(responseBody);
        return matcher.find() ? matcher.group(1) : responseBody;
    }

    private static byte[] gzip(byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(data);
        }
        return out.toByteArray();
    }

    private static String sha256(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
