package com.dyrnq.sbs.e2e;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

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
}
