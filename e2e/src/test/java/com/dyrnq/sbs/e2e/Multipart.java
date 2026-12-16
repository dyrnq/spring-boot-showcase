package com.dyrnq.sbs.e2e;

import java.io.ByteArrayOutputStream;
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

    private void write(String text) {
        body.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }
}
