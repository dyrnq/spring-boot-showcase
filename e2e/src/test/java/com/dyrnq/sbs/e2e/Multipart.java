package com.dyrnq.sbs.e2e;

import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * 手工拼装 multipart/form-data 请求体。
 *
 * <p>JDK 自带的 HttpClient 没有 multipart 支持，这里按 RFC 7578 手工拼，
 * 顺便可以精确控制 filename，从而覆盖路径穿越这类场景。</p>
 */
final class Multipart {

    private static final String CRLF = "\r\n";

    private final String boundary = "----SbsE2e" + UUID.randomUUID().toString().replace("-", "");
    private final ByteArrayOutputStream body = new ByteArrayOutputStream();

    Multipart text(String name, String value) {
        write("--" + boundary + CRLF);
        write("Content-Disposition: form-data; name=\"" + name + "\"" + CRLF);
        write("Content-Type: text/plain; charset=UTF-8" + CRLF);
        write(CRLF);
        write(value);
        write(CRLF);
        return this;
    }

    Multipart json(String name, String json) {
        write("--" + boundary + CRLF);
        write("Content-Disposition: form-data; name=\"" + name + "\"" + CRLF);
        write("Content-Type: application/json; charset=UTF-8" + CRLF);
        write(CRLF);
        write(json);
        write(CRLF);
        return this;
    }

    Multipart file(String name, String filename, byte[] content) {
        write("--" + boundary + CRLF);
        write("Content-Disposition: form-data; name=\"" + name + "\"; filename=\"" + filename + "\"" + CRLF);
        write("Content-Type: application/octet-stream" + CRLF);
        write(CRLF);
        body.writeBytes(content);
        write(CRLF);
        return this;
    }

    /**
     * 带 Content-Transfer-Encoding 的文件 part。
     *
     * <p>用于观察各容器对 {@code base64} 编码 part 的处理差异。</p>
     */
    Multipart fileWithCte(String name, String filename, String contentType, String transferEncoding, byte[] content) {
        write("--" + boundary + CRLF);
        write("Content-Disposition: form-data; name=\"" + name + "\"; filename=\"" + filename + "\"" + CRLF);
        write("Content-Type: " + contentType + CRLF);
        write("Content-Transfer-Encoding: " + transferEncoding + CRLF);
        write(CRLF);
        body.writeBytes(content);
        write(CRLF);
        return this;
    }

    /**
     * 带 Content-Encoding 的文件 part，和 {@code Content-Transfer-Encoding} 是两回事。
     */
    Multipart fileWithContentEncoding(String name, String filename, String contentEncoding, byte[] content) {
        write("--" + boundary + CRLF);
        write("Content-Disposition: form-data; name=\"" + name + "\"; filename=\"" + filename + "\"" + CRLF);
        write("Content-Type: application/octet-stream" + CRLF);
        write("Content-Encoding: " + contentEncoding + CRLF);
        write(CRLF);
        body.writeBytes(content);
        write(CRLF);
        return this;
    }

    /**
     * part 头部长度可自定义，用于探测各容器的 part header 上限。
     */
    Multipart fileWithBigHeader(String name, String filename, int headerPadding) {
        write("--" + boundary + CRLF);
        write("Content-Disposition: form-data; name=\"" + name + "\"; filename=\"" + filename + "\"" + CRLF);
        write("Content-Type: application/octet-stream" + CRLF);
        write("X-Padding: " + "p".repeat(headerPadding) + CRLF);
        write(CRLF);
        body.writeBytes("hello".getBytes(StandardCharsets.UTF_8));
        write(CRLF);
        return this;
    }

    /**
     * 用 RFC 5987 的 {@code filename*=} 传文件名，不带普通的 {@code filename=}。
     */
    Multipart fileWithFilenameStar(String name, String filename, byte[] content) {
        write("--" + boundary + CRLF);
        write("Content-Disposition: form-data; name=\"" + name + "\"; filename*=UTF-8''"
                + percentEncode(filename) + CRLF);
        write("Content-Type: application/octet-stream" + CRLF);
        write(CRLF);
        body.writeBytes(content);
        write(CRLF);
        return this;
    }

    /**
     * 只有一个 {@code Content-Disposition} 头，没有 {@code Content-Type}。
     */
    Multipart fileWithoutContentType(String name, String filename, byte[] content) {
        write("--" + boundary + CRLF);
        write("Content-Disposition: form-data; name=\"" + name + "\"; filename=\"" + filename + "\"" + CRLF);
        write(CRLF);
        body.writeBytes(content);
        write(CRLF);
        return this;
    }

    /**
     * 同一个 part 上写两个 {@code Content-Disposition} 头。
     */
    Multipart fileWithDuplicateDisposition(String name, String filename, byte[] content) {
        write("--" + boundary + CRLF);
        write("Content-Disposition: form-data; name=\"" + name + "\"; filename=\"" + filename + "\"" + CRLF);
        write("Content-Disposition: form-data; name=\"" + name + "\"; filename=\"other-" + filename + "\"" + CRLF);
        write("Content-Type: application/octet-stream" + CRLF);
        write(CRLF);
        body.writeBytes(content);
        write(CRLF);
        return this;
    }

    /**
     * part 头用小写，容器对头名的大小写敏感程度不一样。
     */
    Multipart fileWithLowerCaseHeaders(String name, String filename, byte[] content) {
        write("--" + boundary + CRLF);
        write("content-disposition: form-data; name=\"" + name + "\"; filename=\"" + filename + "\"" + CRLF);
        write("content-type: application/octet-stream" + CRLF);
        write(CRLF);
        body.writeBytes(content);
        write(CRLF);
        return this;
    }

    byte[] build() {
        write("--" + boundary + "--" + CRLF);
        return body.toByteArray();
    }

    /**
     * 不带结束边界的 body，用来模拟"上传传到一半客户端就断开了"。
     *
     * <p>注意不能直接用 {@link #build()}：body 完整时容器能解析成功，
     * 剩下的缺失字节会被 swallow 掉，测不到解析失败。</p>
     */
    byte[] buildPartial() {
        return body.toByteArray();
    }

    String contentType() {
        return "multipart/form-data; boundary=" + boundary;
    }

    /**
     * boundary 带引号的 Content-Type，RFC 2046 允许这么写。
     */
    String contentTypeQuoted() {
        return "multipart/form-data; boundary=\"" + boundary + "\"";
    }

    /**
     * 本次请求使用的 boundary，测试里要先拿到它才能构造"内容里含 boundary"的场景。
     */
    String boundary() {
        return boundary;
    }

    private static String percentEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private void write(String text) {
        body.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }
}
