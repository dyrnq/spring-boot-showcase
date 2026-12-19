package com.dyrnq.sbs.e2e;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 裸 socket 发请求，用来构造 JDK HttpClient 造不出来的畸形请求。
 */
final class RawHttp {

    private RawHttp() {
    }

    /**
     * 发一个 {@code Content-Length} 声明得比实际 body 长、然后直接半关闭连接的请求，
     * 模拟客户端上传 multipart 到一半就断开了。
     *
     * @param missingBytes 声明长度比实际 body 多出来的字节数
     * @return 原始响应文本；服务端直接关掉连接时返回空串
     */
    static String postTruncated(int port, String path, String contentType, byte[] body, int missingBytes) {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(15_000);
            String head = "POST " + path + " HTTP/1.1\r\n"
                    + "Host: 127.0.0.1\r\n"
                    + "Content-Type: " + contentType + "\r\n"
                    + "Content-Length: " + (body.length + missingBytes) + "\r\n"
                    + "Connection: close\r\n\r\n";
            OutputStream out = socket.getOutputStream();
            out.write(head.getBytes(StandardCharsets.UTF_8));
            out.write(body);
            out.flush();
            // 只关写方向：服务端读完剩下的 body 时会撞到 EOF
            socket.shutdownOutput();
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * 发任意原始请求文本，返回原始响应文本。
     *
     * <p>请求内容里最好带上 {@code Connection: close}，否则服务端会保持连接，
     * 读响应时只能靠超时兜底。</p>
     */
    static String send(int port, String rawRequest, int socketTimeoutMillis) {
        return new String(sendBytes(port, rawRequest.getBytes(StandardCharsets.UTF_8), socketTimeoutMillis),
                StandardCharsets.UTF_8);
    }

    /**
     * 发任意原始请求字节，返回原始响应字节。
     *
     * <p>看二进制响应用这个 —— 比如 h2c，Jetty 直接回 HTTP/2 帧，按文本解码会乱码。
     * 服务端保持连接不关时，读到 socket 超时为止，返回已经读到的部分。</p>
     */
    static byte[] sendBytes(int port, byte[] rawRequest, int socketTimeoutMillis) {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(socketTimeoutMillis);
            OutputStream out = socket.getOutputStream();
            out.write(rawRequest);
            out.flush();
            return readUntilEofOrTimeout(socket.getInputStream());
        } catch (IOException e) {
            return new byte[0];
        }
    }

    /**
     * 分段慢速发送，每段之间隔 {@code delayMillis}，用来观察容器的请求读取超时。
     *
     * @return 原始响应文本；服务端直接掐断连接时返回空串
     */
    static String sendSlowly(int port, List<String> chunks, long delayMillis, int socketTimeoutMillis) {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(socketTimeoutMillis);
            OutputStream out = socket.getOutputStream();
            for (String chunk : chunks) {
                out.write(chunk.getBytes(StandardCharsets.UTF_8));
                out.flush();
                if (!chunk.isEmpty()) {
                    Thread.sleep(delayMillis);
                }
            }
            return new String(readUntilEofOrTimeout(socket.getInputStream()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        }
    }

    /**
     * 从原始响应里取状态码；连接被直接关掉（没有响应）时返回 0。
     */
    static int status(String rawResponse) {
        if (rawResponse == null || rawResponse.isBlank()) {
            return 0;
        }
        String[] parts = rawResponse.split("\r\n", 2)[0].split(" ");
        if (parts.length < 2) {
            return 0;
        }
        try {
            return Integer.parseInt(parts[1].trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * 从原始响应里取状态行，例如 {@code HTTP/1.1 400 Bad Request}。
     */
    static String statusLine(String rawResponse) {
        if (rawResponse == null || rawResponse.isBlank()) {
            return "";
        }
        return rawResponse.split("\r\n", 2)[0];
    }

    /**
     * 从原始响应里取某个响应头的值；没有这个头时返回 {@code null}。
     */
    static String header(String rawResponse, String name) {
        if (rawResponse == null || rawResponse.isBlank()) {
            return null;
        }
        int headEnd = rawResponse.indexOf("\r\n\r\n");
        String head = headEnd < 0 ? rawResponse : rawResponse.substring(0, headEnd);
        for (String line : head.split("\r\n")) {
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            if (line.substring(0, colon).trim().equalsIgnoreCase(name)) {
                return line.substring(colon + 1).trim();
            }
        }
        return null;
    }

    /**
     * 从原始响应里取全部响应头名。
     */
    static List<String> headerNames(String rawResponse) {
        List<String> names = new ArrayList<>();
        if (rawResponse == null || rawResponse.isBlank()) {
            return names;
        }
        int headEnd = rawResponse.indexOf("\r\n\r\n");
        String head = headEnd < 0 ? rawResponse : rawResponse.substring(0, headEnd);
        String[] lines = head.split("\r\n");
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) {
                names.add(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT));
            }
        }
        return names;
    }

    private static byte[] readUntilEofOrTimeout(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        try {
            while (true) {
                int read = in.read(chunk);
                if (read < 0) {
                    break;
                }
                buffer.write(chunk, 0, read);
            }
        } catch (SocketTimeoutException e) {
            // 服务端保持连接不关：把已经读到的部分返回
        }
        return buffer.toByteArray();
    }
}
