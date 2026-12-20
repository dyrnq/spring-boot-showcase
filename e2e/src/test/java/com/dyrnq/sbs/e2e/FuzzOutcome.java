package com.dyrnq.sbs.e2e;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 一个容器对某个畸形请求的反应，归一化之后的样子。
 *
 * @param container    容器模块名
 * @param status       状态码；{@code 0} 表示响应里没有状态行
 * @param statusLine   状态行原文，例如 {@code HTTP/1.1 400 Bad Request}
 * @param kind         响应形态：响应 / 无响应 / 无状态行
 * @param bodyClass    响应体的粗分类：空 / json / html / 文本
 * @param bodySnippet  响应体开头的一小段，报告里用
 */
record FuzzOutcome(String container, int status, String statusLine, String kind,
                   String bodyClass, String bodySnippet) {

    /** 没有状态行时的状态码。 */
    static final int NO_RESPONSE = 0;

    /** 正常回了一个响应。 */
    static final String KIND_RESPONSE = "响应";

    /** 压根没回（连接被掐断，或者一直等着）。 */
    static final String KIND_SILENT = "无响应";

    /** 回了一段没有状态行的内容 —— HTTP/0.9 那种老写法。 */
    static final String KIND_NO_STATUS_LINE = "无状态行";

    /**
     * 解析原始响应字节。
     */
    static FuzzOutcome of(String container, byte[] raw) {
        if (raw.length == 0) {
            return new FuzzOutcome(container, NO_RESPONSE, "", KIND_SILENT, "无响应", "");
        }
        byte[] response = dropInterimResponse(raw);
        String text = new String(response, StandardCharsets.ISO_8859_1);

        int headEnd = text.indexOf("\r\n\r\n");
        String head = headEnd < 0 ? text : text.substring(0, headEnd);
        String statusLine = RawHttp.statusLine(text);
        if (statusLine.isBlank()) {
            // 没有状态行：HTTP/0.9 那种只回 body 的老响应
            return new FuzzOutcome(container, NO_RESPONSE, "", KIND_NO_STATUS_LINE,
                    "无状态行", snippet(bodyText(response, headEnd, head)));
        }

        int status = RawHttp.status(text);
        String contentType = RawHttp.header(text, "Content-Type");
        String body = bodyText(response, headEnd, head);
        return new FuzzOutcome(container, status, statusLine, KIND_RESPONSE,
                classify(contentType, body), snippet(body));
    }

    /**
     * {@code Expect: 100-continue} 的场景下，原始响应前面还有一段 100，
     * 那不是最终响应，丢掉它再解析。
     */
    private static byte[] dropInterimResponse(byte[] raw) {
        String text = new String(raw, StandardCharsets.ISO_8859_1);
        if (!text.startsWith("HTTP/1.1 100")) {
            return raw;
        }
        int headEnd = text.indexOf("\r\n\r\n");
        if (headEnd < 0) {
            return raw;
        }
        byte[] rest = new byte[raw.length - headEnd - 4];
        System.arraycopy(raw, headEnd + 4, rest, 0, rest.length);
        return rest;
    }

    /**
     * 取出响应体。
     *
     * <p>chunked 的响应体里混着分块长度，先拆掉再看正文 ——
     * Tomcat 是边压边发的，不拆的话看到的是 {@code 55 {"message":...} 0} 这种。</p>
     */
    private static String bodyText(byte[] response, int headEnd, String head) {
        if (headEnd < 0) {
            return "";
        }
        byte[] body = new byte[response.length - headEnd - 4];
        System.arraycopy(response, headEnd + 4, body, 0, body.length);
        if (isChunked(head)) {
            body = dechunk(body);
        }
        return new String(body, StandardCharsets.UTF_8);
    }

    private static boolean isChunked(String head) {
        for (String line : head.split("\r\n")) {
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim().toLowerCase(Locale.ROOT);
            if (name.equals("transfer-encoding") && value.contains("chunked")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 把 chunked 的响应体还原成正文。
     */
    private static byte[] dechunk(byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int pos = 0;
        while (pos < body.length) {
            int lineEnd = indexOf(body, "\r\n", pos);
            if (lineEnd < 0) {
                break;
            }
            String sizeLine = new String(body, pos, lineEnd - pos, StandardCharsets.ISO_8859_1);
            int semicolon = sizeLine.indexOf(';');
            if (semicolon >= 0) {
                sizeLine = sizeLine.substring(0, semicolon);
            }
            int size;
            try {
                size = Integer.parseInt(sizeLine.trim(), 16);
            } catch (NumberFormatException e) {
                break;
            }
            pos = lineEnd + 2;
            if (size == 0) {
                break;
            }
            int available = Math.min(size, body.length - pos);
            out.write(body, pos, available);
            pos += size + 2;
        }
        return out.toByteArray();
    }

    /**
     * 响应体的粗分类。
     *
     * <p>只分到"空 / json / html / 文本"这一层就够了 ——
     * 再细就变成三家错误页的逐字对比，那是噪声不是信号。</p>
     */
    private static String classify(String contentType, String body) {
        if (body.isBlank()) {
            return "空";
        }
        String type = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (type.contains("json")) {
            return "json";
        }
        if (type.contains("html")) {
            return "html";
        }
        if (type.contains("xml")) {
            return "xml";
        }
        return "文本";
    }

    /**
     * 响应体开头的一小段，压成一行。
     */
    private static String snippet(String body) {
        if (body.isBlank()) {
            return "";
        }
        String oneLine = body.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= 200 ? oneLine : oneLine.substring(0, 200) + "...";
    }

    private static int indexOf(byte[] data, String needle, int from) {
        byte[] target = needle.getBytes(StandardCharsets.ISO_8859_1);
        for (int i = from; i + target.length <= data.length; i++) {
            boolean match = true;
            for (int j = 0; j < target.length; j++) {
                if (data[i + j] != target[j]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return i;
            }
        }
        return -1;
    }
}
