package com.dyrnq.sbs.e2e;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 起一个只收请求、不做业务处理的 socket，把客户端发过来的报文抓下来。
 *
 * <p>用来观察「两个 HTTP 客户端在报文层面到底差在哪」——
 * 服务端解析之后的结果一样，不代表发出去的报文一样。</p>
 */
final class RequestCapture {

    private RequestCapture() {
    }

    /**
     * 一次抓包的结果。
     *
     * @param head 请求头（含结尾的空行）
     * @param body 请求体
     */
    record Captured(String head, String body) {

        /**
         * 请求头里某个头的值；没有这个头时返回 {@code null}。
         */
        String header(String name) {
            for (String line : head.split("\r\n")) {
                int colon = line.indexOf(':');
                if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase(name)) {
                    return line.substring(colon + 1).trim();
                }
            }
            return null;
        }

        /**
         * 请求体里有没有这段文字。
         */
        boolean bodyContains(String text) {
            return body.contains(text);
        }
    }

    /**
     * 发请求的回调，参数是抓包服务器的地址。
     */
    interface Sender {
        void send(URI uri) throws Exception;
    }

    /**
     * 让 {@code sender} 往一个临时 socket 上发一次请求，把报文抓下来。
     *
     * <p>抓包服务器按 {@code Content-Length} 读满请求体之后回一个空的 200，
     * 客户端因此能把整个请求写完，看到的就是完整的报文。</p>
     */
    static Captured capture(Sender sender) throws Exception {
        try (ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Captured[] result = new Captured[1];
            Thread worker = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(10_000);
                    InputStream in = socket.getInputStream();
                    String head = readHead(in);
                    byte[] body = readBody(in, contentLength(head));
                    result[0] = new Captured(head, new String(body, StandardCharsets.ISO_8859_1));

                    OutputStream out = socket.getOutputStream();
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                } catch (IOException ignored) {
                    // 抓包失败就留着 result[0] 为 null
                }
            });
            worker.setDaemon(true);
            worker.start();

            sender.send(URI.create("http://127.0.0.1:" + server.getLocalPort() + "/upload-part"));
            worker.join(15_000);

            if (result[0] == null) {
                throw new IllegalStateException("没有抓到请求");
            }
            return result[0];
        }
    }

    /**
     * 读请求头，直到遇到结尾的空行。
     */
    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int matched = 0;
        while (matched < 4) {
            int read = in.read();
            if (read < 0) {
                break;
            }
            buffer.write(read);
            matched = switch (matched) {
                case 0 -> read == '\r' ? 1 : 0;
                case 1 -> read == '\n' ? 2 : 0;
                case 2 -> read == '\r' ? 3 : 0;
                default -> read == '\n' ? 4 : 0;
            };
        }
        return buffer.toString(StandardCharsets.ISO_8859_1);
    }

    /**
     * 请求头里声明的请求体长度；没有 {@code Content-Length} 时返回 -1。
     */
    private static int contentLength(String head) {
        for (String line : head.split("\r\n")) {
            int colon = line.indexOf(':');
            if (colon > 0 && line.substring(0, colon).trim().toLowerCase(Locale.ROOT).equals("content-length")) {
                try {
                    return Integer.parseInt(line.substring(colon + 1).trim());
                } catch (NumberFormatException e) {
                    return -1;
                }
            }
        }
        return -1;
    }

    /**
     * 按 {@code Content-Length} 读满请求体。
     */
    private static byte[] readBody(InputStream in, int length) throws IOException {
        if (length <= 0) {
            return new byte[0];
        }
        byte[] body = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(body, offset, length - offset);
            if (read < 0) {
                break;
            }
            offset += read;
        }
        return offset == length ? body : java.util.Arrays.copyOf(body, offset);
    }
}
