package com.dyrnq.sbs.e2e;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 配置属性支持矩阵的观察逻辑。
 *
 * <p>每条属性对应一个 {@link Probe}：容器带着这条配置起来之后，
 * 探针去发一个能暴露差异的请求，看这条配置到底有没有真的生效。
 * 探针只回答"生效了没有"，具体看到了什么放进 {@link Verdict#detail()}，
 * 断言失败时这段文字会直接出现在失败信息里。</p>
 *
 * <p>探针的取值都是刻意挑过的：<b>配置生效时的表现必须和默认表现不一样</b>，
 * 否则就分不清"配置生效了"和"默认本来就是这样"。</p>
 */
final class PropertyProbe {

    /**
     * 表单探针里带的一个标记值，用来判断参数有没有被真的解析出来。
     */
    private static final String FORM_MARKER = "SbsFormMarker";

    /**
     * 一次观察的结论。
     *
     * @param applied 配置有没有生效
     * @param detail  观察到的现象，断言失败时会打出来
     */
    record Verdict(boolean applied, String detail) {

        static Verdict yes(String detail) {
            return new Verdict(true, detail);
        }

        static Verdict no(String detail) {
            return new Verdict(false, detail);
        }
    }

    /**
     * 观察一条配置是不是生效了。
     */
    interface Probe {
        Verdict run(ContainerApp app) throws Exception;
    }

    private static final Map<String, Probe> REGISTRY = new LinkedHashMap<>();

    private PropertyProbe() {
    }

    static {
        // server.server-header：Tomcat 能改，Jetty 和 Undertow 都不理它
        REGISTRY.put("prop-server-header", app -> {
            HttpResponse<String> response = app.get("/get");
            String server = response.headers().firstValue("Server").orElse("(响应里没有 Server 头)");
            return "SbsProbe".equals(server)
                    ? Verdict.yes("响应头 Server: " + server)
                    : Verdict.no("响应头 Server: " + server);
        });

        // server.error.include-message：500 的响应体里带不带异常消息
        REGISTRY.put("prop-error-include-message", app -> {
            HttpResponse<String> response = app.get("/probe/boom");
            boolean has = response.body().contains("sbs-probe-boom");
            return has
                    ? Verdict.yes("500 响应体里带上了异常消息")
                    : Verdict.no("500 响应体里没有异常消息: " + abbreviate(response.body()));
        });

        // server.error.include-stacktrace：500 的响应体里带不带堆栈
        REGISTRY.put("prop-error-include-stacktrace", app -> {
            HttpResponse<String> response = app.get("/probe/boom");
            boolean has = response.body().contains("java.lang.IllegalStateException");
            return has
                    ? Verdict.yes("500 响应体里带上了堆栈")
                    : Verdict.no("500 响应体里没有堆栈: " + abbreviate(response.body()));
        });

        // server.error.whitelabel.enabled：关掉之后 404 不再是 Boot 的白页，
        // 而是容器自己的错误页 —— 所以要看响应体，不能只看 Content-Type（三家都还是 text/html）
        REGISTRY.put("prop-error-whitelabel", app -> {
            HttpResponse<String> response = app.get("/no-such-path-here", "Accept", "text/html");
            boolean whitelabel = response.body().contains("Whitelabel");
            return whitelabel
                    ? Verdict.no("404 响应还是 Boot 的白页")
                    : Verdict.yes("404 响应换成了容器自己的错误页: " + abbreviate(response.body()));
        });

        // server.compression.enabled：带上 Accept-Encoding: gzip 之后响应有没有被压
        REGISTRY.put("prop-compression-enabled", app -> {
            String raw = RawHttp.send(app.port(),
                    "GET /hello/5000 HTTP/1.1\r\n"
                            + "Host: 127.0.0.1\r\n"
                            + "Accept-Encoding: gzip\r\n"
                            + "Connection: close\r\n\r\n",
                    15_000);
            String encoding = RawHttp.header(raw, "Content-Encoding");
            return "gzip".equalsIgnoreCase(encoding)
                    ? Verdict.yes("响应头 Content-Encoding: " + encoding)
                    : Verdict.no("响应里没有 Content-Encoding: gzip，实际是 " + encoding);
        });

        // server.servlet.context-path：所有路径都要挪到前缀下面
        REGISTRY.put("prop-servlet-context-path", app -> {
            int prefixed = app.get("/sbs/get").statusCode();
            int root = app.get("/get").statusCode();
            return prefixed == 200 && root == 404
                    ? Verdict.yes("/sbs/get 返回 " + prefixed + "，/get 返回 " + root)
                    : Verdict.no("/sbs/get 返回 " + prefixed + "，/get 返回 " + root);
        });

        // server.max-http-request-header-size：超长请求头要被拒
        REGISTRY.put("prop-max-http-request-header-size", PropertyProbe::bigHeaderRejected);

        // server.max-http-header-size：Boot 3.4 里已经删掉的旧属性，用同一个探针看它还有没有用
        REGISTRY.put("prop-max-http-header-size", PropertyProbe::bigHeaderRejected);

        // 表单体大小上限：tomcat / jetty / undertow 各有一条自己的属性
        REGISTRY.put("prop-tomcat-max-http-form-post-size", app -> formPostOverLimit(app));
        REGISTRY.put("prop-jetty-max-http-form-post-size", app -> formPostOverLimit(app));
        REGISTRY.put("prop-undertow-max-http-post-size", app -> formPostOverLimit(app));

        // 已废弃的三个 post size 属性：配了也不该有任何影响
        REGISTRY.put("prop-max-http-post-size", app -> formPostOverLimit(app));
        REGISTRY.put("prop-tomcat-max-http-post-size", app -> formPostOverLimit(app));
        REGISTRY.put("prop-jetty-max-http-post-size", app -> formPostOverLimit(app));

        // server.tomcat.max-part-header-size：part 头上限
        REGISTRY.put("prop-tomcat-max-part-header-size", app -> {
            Multipart multipart = new Multipart().fileWithBigHeader("file", "part-header.txt", 200);
            int status = app.post("/upload-part", multipart.contentType(), multipart.build()).statusCode();
            return status != 200
                    ? Verdict.yes("part 头超限被拒，状态码 " + status)
                    : Verdict.no("part 头超限照样上传成功，状态码 " + status);
        });

        // server.tomcat.max-part-count：part 个数上限
        REGISTRY.put("prop-tomcat-max-part-count", app -> {
            Multipart multipart = new Multipart()
                    .file("file", "part-count.txt", "part".getBytes(StandardCharsets.UTF_8))
                    .text("a", "1")
                    .text("b", "2");
            int status = app.post("/upload-part", multipart.contentType(), multipart.build()).statusCode();
            return status != 200
                    ? Verdict.yes("part 个数超限被拒，状态码 " + status)
                    : Verdict.no("3 个 part 照样上传成功，状态码 " + status);
        });

        // server.jetty.max-form-keys：表单参数个数上限
        REGISTRY.put("prop-jetty-max-form-keys", app -> {
            int status = formParamCountStatus(app, 3);
            return status != 200
                    ? Verdict.yes("3 个表单参数被拒，状态码 " + status)
                    : Verdict.no("3 个表单参数照样被接受，状态码 " + status);
        });

        // server.undertow.max-parameters：表单参数个数上限
        REGISTRY.put("prop-undertow-max-parameters", app -> {
            int status = formParamCountStatus(app, 3);
            return status != 200
                    ? Verdict.yes("3 个表单参数被拒，状态码 " + status)
                    : Verdict.no("3 个表单参数照样被接受，状态码 " + status);
        });

        // 三个容器各自的连接超时开关，语义不完全一样，见 connectionTimeout
        REGISTRY.put("prop-tomcat-connection-timeout", PropertyProbe::connectionTimeout);
        REGISTRY.put("prop-jetty-connection-idle-timeout", PropertyProbe::connectionTimeout);
        REGISTRY.put("prop-undertow-no-request-timeout", PropertyProbe::connectionTimeout);

        // server.connection-timeout：Boot 3.4 里已经删掉的通用属性
        REGISTRY.put("prop-connection-timeout", PropertyProbe::connectionTimeout);
    }

    /**
     * 取一条属性的观察逻辑。
     */
    static Probe get(String id) {
        Probe probe = REGISTRY.get(id);
        if (probe == null) {
            throw new IllegalStateException("没有 id 为 " + id + " 的配置属性探针");
        }
        return probe;
    }

    /**
     * 发一个带 4KB 请求头的请求，看容器还收不收。
     */
    private static Verdict bigHeaderRejected(ContainerApp app) {
        int status = bigHeaderStatus(app);
        return status != 200
                ? Verdict.yes("4KB 的请求头被拒，状态码 " + status)
                : Verdict.no("4KB 的请求头照样被接受了，状态码 " + status);
    }

    /**
     * 发一个带 4KB 请求头的请求，返回状态码。
     */
    private static int bigHeaderStatus(ContainerApp app) {
        String raw = RawHttp.send(app.port(),
                "GET /get HTTP/1.1\r\n"
                        + "Host: 127.0.0.1\r\n"
                        + "X-Padding: " + "p".repeat(4096) + "\r\n"
                        + "Connection: close\r\n\r\n",
                15_000);
        return RawHttp.status(raw);
    }

    /**
     * 发一个"参数 + 填充"的表单，看参数还在不在。
     *
     * <p>容器限制表单体大小的时候<b>不会</b>直接回 4xx ——
     * Tomcat 只是不再解析参数，请求照样是 200，只是参数全成了 null。
     * 所以能观察到的信号是"参数有没有被丢掉"，不是状态码。</p>
     */
    private static Verdict formPostOverLimit(ContainerApp app) throws Exception {
        String body = "name=" + FORM_MARKER + "&padding=" + "v".repeat(64 * 1024);
        HttpResponse<String> response = app.post("/user/add", "application/x-www-form-urlencoded",
                body.toString().getBytes(StandardCharsets.UTF_8));
        boolean parsed = response.body().contains("\"name\":\"" + FORM_MARKER + "\"");
        return parsed
                ? Verdict.no("表单参数照样被解析了，这条配置没有起作用")
                : Verdict.yes("表单参数被丢掉了，状态码 " + response.statusCode()
                + "，响应体 " + abbreviate(response.body()));
    }

    /**
     * 发若干个表单参数，返回状态码。
     */
    private static int formParamCountStatus(ContainerApp app, int paramCount) throws Exception {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < paramCount; i++) {
            body.append("p").append(i).append("=1");
            if (i < paramCount - 1) {
                body.append("&");
            }
        }
        HttpResponse<String> response = app.post("/user/add", "application/x-www-form-urlencoded",
                body.toString().getBytes(StandardCharsets.UTF_8));
        return response.statusCode();
    }

    /**
     * 连上之后什么都不发，看容器多久把连接掐掉。
     *
     * <p>掐断了说明这条超时配置生效了；一直没掐断说明这条配置没起作用 ——
     * 容器用的是自己的默认值（Tomcat 20 秒、Jetty 30 秒、Undertow 60 秒），
     * 都比探针的等待窗口长。</p>
     *
     * <p>发一半请求头是不行的：undertow 的 {@code no-request-timeout} 只管空闲连接，
     * 收到半个请求头之后它反而不掐了。</p>
     */
    private static Verdict connectionTimeout(ContainerApp app) {
        long elapsed = RawHttp.connectAndAwaitClose(app.port(), 8_000);
        return elapsed > 0
                ? Verdict.yes(elapsed + " ms 后连接被掐断")
                : Verdict.no("8 秒内连接一直没被掐断");
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "(null)";
        }
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= 300 ? oneLine : oneLine.substring(0, 300) + "...";
    }
}
