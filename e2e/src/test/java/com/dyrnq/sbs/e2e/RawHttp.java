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
     * 发一个带 {@code Expect: 100-continue} 的请求。
     *
     * <p>先只发请求头，读到服务器的第一段响应头：如果是 {@code 100 Continue}，
     * 就把 body 发出去，再读最终响应；如果服务器没给 100 而直接给了最终响应，
     * body 就不发了，直接把已经读到的内容返回。</p>
     *
     * @return 完整的原始响应文本，中间的 {@code 100 Continue} 也在里面
     */
    static String sendExpectContinue(int port, String head, byte[] body, int socketTimeoutMillis) {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(socketTimeoutMillis);
            OutputStream out = socket.getOutputStream();
            out.write(head.getBytes(StandardCharsets.UTF_8));
            out.flush();

            ByteArrayOutputStream first = new ByteArrayOutputStream();
            byte[] one = new byte[1];
            while (indexOfHeadEnd(first.toByteArray()) < 0) {
                int read = socket.getInputStream().read(one);
                if (read < 0) {
                    break;
                }
                first.write(one, 0, read);
            }
            byte[] firstBytes = first.toByteArray();
            String firstText = new String(firstBytes, StandardCharsets.UTF_8);

            // 只有服务器明确回了 100 Continue，才发 body
            if (firstText.startsWith("HTTP/1.1 100")) {
                out.write(body);
                out.flush();
            }

            ByteArrayOutputStream all = new ByteArrayOutputStream();
            all.write(firstBytes);
            all.write(readUntilEofOrTimeout(socket.getInputStream()));
            return new String(all.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * 发任意原始请求字节，发完立刻关掉写方向，再把响应读完。
     *
     * <p>关掉写方向（发一个 FIN）是为了让服务端知道 body 到头了 ——
     * 声明的 {@code Content-Length} 比实际长度大时，服务端会一直等着，
     * 差分测试就会卡在这一条上。</p>
     *
     * <p>响应读够了就停：响应头读全、而且 {@code Content-Length} 对得上，
     * 不用等服务端关连接。</p>
     */
    static byte[] sendBytesAndCloseWrite(int port, byte[] rawRequest, int socketTimeoutMillis) {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(socketTimeoutMillis);
            OutputStream out = socket.getOutputStream();
            out.write(rawRequest);
            out.flush();
            // 只关写方向：服务端读完剩下的 body 时会撞到 EOF
            socket.shutdownOutput();
            return readResponse(socket.getInputStream());
        } catch (IOException e) {
            return new byte[0];
        }
    }

    /**
     * 从一个已经连上的 socket 上读一个完整的响应。
     *
     * <p>响应头读全、而且 {@code Content-Length} 对得上就算收完。</p>
     *
     * @return 原始响应文本；服务端把连接关掉、一个字节都没吐出来时返回 {@code null} ——
     *         这是"容器主动掐断连接"的信号，要和"响应读完了"分得开
     * @throws SocketTimeoutException 服务端既没回应也没关连接
     */
    static String readResponse(Socket socket) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        while (true) {
            int read = socket.getInputStream().read(chunk);
            if (read < 0) {
                // 服务端把连接关了
                return buffer.size() == 0 ? null : buffer.toString(StandardCharsets.UTF_8);
            }
            buffer.write(chunk, 0, read);
            if (responseComplete(buffer.toByteArray()) || chunkedComplete(buffer.toByteArray())) {
                break;
            }
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }

    /**
     * chunked 响应读到结尾标记（{@code 0\r\n\r\n}）就算完了。
     */
    private static boolean chunkedComplete(byte[] data) {
        int length = data.length;
        return length >= 5 && data[length - 5] == '0' && data[length - 4] == '\r'
                && data[length - 3] == '\n' && data[length - 2] == '\r' && data[length - 1] == '\n';
    }

    /**
     * 读响应，读够了就停。
     */
    private static byte[] readResponse(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        try {
            while (true) {
                int read = in.read(chunk);
                if (read < 0) {
                    break;
                }
                buffer.write(chunk, 0, read);
                if (responseComplete(buffer.toByteArray())) {
                    break;
                }
            }
        } catch (SocketTimeoutException e) {
            // 服务端保持连接不关：把已经读到的部分返回
        }
        return buffer.toByteArray();
    }

    /**
     * 响应头读全了、而且 body 长度对得上，就算收完。
     *
     * <p>没有 {@code Content-Length}（比如 chunked）就等服务端关连接，
     * 那说明它打算把连接用完。</p>
     */
    private static boolean responseComplete(byte[] data) {
        int headEnd = findHeadEnd(data);
        if (headEnd < 0) {
            return false;
        }
        String head = new String(data, 0, headEnd, StandardCharsets.ISO_8859_1);
        int contentLength = -1;
        boolean chunked = false;
        for (String line : head.split("\r\n")) {
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            if (name.equals("content-length")) {
                try {
                    contentLength = Integer.parseInt(value);
                } catch (NumberFormatException e) {
                    contentLength = -1;
                }
            } else if (name.equals("transfer-encoding") && value.toLowerCase(Locale.ROOT).contains("chunked")) {
                chunked = true;
            }
        }
        if (chunked || contentLength < 0) {
            return false;
        }
        return data.length >= headEnd + 4 + contentLength;
    }

    /**
     * 找响应头的结束位置（{@code \r\n\r\n}），没有则返回 -1。
     */
    private static int findHeadEnd(byte[] data) {
        for (int i = 0; i + 3 < data.length; i++) {
            if (data[i] == '\r' && data[i + 1] == '\n' && data[i + 2] == '\r' && data[i + 3] == '\n') {
                return i;
            }
        }
        return -1;
    }

    /**
     * 找响应头的结束位置（{@code \r\n\r\n}），没有则返回 -1。
     */
    private static int indexOfHeadEnd(byte[] data) {
        if (data.length < 4) {
            return -1;
        }
        int start = data.length - 4;
        if (data[start] == '\r' && data[start + 1] == '\n'
                && data[start + 2] == '\r' && data[start + 3] == '\n') {
            return start;
        }
        return -1;
    }

    /**
     * 只发一半请求头，然后就等连接被掐断。
     *
     * <p>用来测容器的请求读取超时：发完请求头的前半截就不动了，
     * 容器要么在超时后关掉连接，要么一直等着。</p>
     *
     * @return 从第一次写出到连接被关掉的毫秒数；连接一直没被关掉（读超时）返回 -1
     */
    static long sendPartiallyAndAwaitClose(int port, String partialHead, int socketTimeoutMillis) {
        long start = System.nanoTime();
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(socketTimeoutMillis);
            OutputStream out = socket.getOutputStream();
            out.write(partialHead.getBytes(StandardCharsets.UTF_8));
            out.flush();
            byte[] buffer = new byte[1024];
            int read = socket.getInputStream().read(buffer);
            if (read < 0) {
                // 连接被对端关掉了
                return (System.nanoTime() - start) / 1_000_000;
            }
            // 服务端直接回了响应，说明没有掐断
            return -1;
        } catch (SocketTimeoutException e) {
            return -1;
        } catch (IOException e) {
            // 写的时候对端已经关了连接
            return (System.nanoTime() - start) / 1_000_000;
        }
    }

    /**
     * 连上之后什么都不发，等连接被掐断。
     *
     * <p>用来测容器的连接超时：连接空着不吭声，容器要么在超时后关掉它，要么一直等着。
     * 三个容器的超时开关都是"连接空多久就关掉"这个语义 ——
     * 其中 undertow 的 {@code no-request-timeout} 只管空闲连接，
     * 发了一半请求头它反而不掐。</p>
     *
     * @return 从连上到连接被关掉的毫秒数；连接一直没被关掉（读超时）返回 -1
     */
    static long connectAndAwaitClose(int port, int socketTimeoutMillis) {
        long start = System.nanoTime();
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(socketTimeoutMillis);
            int read = socket.getInputStream().read(new byte[1024]);
            if (read < 0) {
                // 连接被对端关掉了
                return (System.nanoTime() - start) / 1_000_000;
            }
            // 服务端直接回了响应，说明没有掐断
            return -1;
        } catch (SocketTimeoutException e) {
            return -1;
        } catch (IOException e) {
            // 写的时候对端已经关了连接
            return (System.nanoTime() - start) / 1_000_000;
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
     * 取最后一个响应的状态码。
     *
     * <p>带 {@code 100 Continue} 的响应里前面还有一个中间响应，
     * {@link #status(String)} 取的是第一个那个，要拿最终状态码得用这个。</p>
     */
    static int finalStatus(String rawResponse) {
        if (rawResponse == null || rawResponse.isBlank()) {
            return 0;
        }
        int index = rawResponse.lastIndexOf("\r\nHTTP/1.");
        return status(index < 0 ? rawResponse : rawResponse.substring(index + 2));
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
