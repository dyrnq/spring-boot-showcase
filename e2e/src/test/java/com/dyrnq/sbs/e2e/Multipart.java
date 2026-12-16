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

    byte[] build() {
        write("--" + boundary + "--" + CRLF);
        return body.toByteArray();
    }

    String contentType() {
        return "multipart/form-data; boundary=" + boundary;
    }

    private void write(String text) {
        body.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }
}
