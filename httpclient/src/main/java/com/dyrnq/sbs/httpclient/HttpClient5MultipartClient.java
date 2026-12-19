package com.dyrnq.sbs.httpclient;

import com.dyrnq.sbs.multipart.MultipartResponse;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.entity.mime.MultipartEntityBuilder;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.ParseException;
import org.apache.hc.core5.http.io.entity.EntityUtils;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;

/**
 * Apache HttpClient 5 的 multipart 上传客户端。
 *
 * <p>抽出来是为了让 {@code MultipartPostExample} 变成一个能直接被 e2e 复用的客户端，
 * 从而和 {@code OkHttpMultipartClient} 放进同一张「客户端 × 容器」对照表里比较。</p>
 */
public final class HttpClient5MultipartClient {

    /**
     * 客户端实例。
     *
     * <p>HttpClient 5 的连接池是线程安全的，复用一个比每次新建省掉反复握手。</p>
     */
    private static final CloseableHttpClient CLIENT = HttpClients.createDefault();

    private HttpClient5MultipartClient() {
    }

    /**
     * 发一个 multipart 请求：若干文本字段 + 一个二进制文件字段。
     *
     * <p>文本字段带 {@code Content-Type: text/plain; charset=UTF-8}，
     * 文件字段带 {@code Content-Type: application/octet-stream}。</p>
     *
     * @param uri        目标地址
     * @param fileField  文件字段名
     * @param file       要上传的文件
     * @param textFields 文本字段
     * @return 状态码和响应体
     */
    public static MultipartResponse postMultipart(URI uri, String fileField, Path file,
                                                   Map<String, String> textFields) throws IOException {
        HttpPost httpPost = new HttpPost(uri.toString());

        MultipartEntityBuilder builder = MultipartEntityBuilder.create()
                .setCharset(StandardCharsets.UTF_8);
        textFields.forEach((name, value) -> builder.addTextBody(name, value, ContentType.TEXT_PLAIN));
        builder.addBinaryBody(fileField, file.toFile(), ContentType.APPLICATION_OCTET_STREAM,
                file.getFileName().toString());

        httpPost.setEntity(builder.build());

        return CLIENT.execute(httpPost,
                response -> new MultipartResponse(response.getCode(), body(response)));
    }

    /**
     * 读响应体。
     *
     * <p>{@code EntityUtils.toString} 抛的是受检的 {@code ParseException}，
     * 这里统一包成 {@link IOException}，调用方只需要处理一种异常。</p>
     */
    private static String body(ClassicHttpResponse response) throws IOException {
        HttpEntity entity = response.getEntity();
        if (entity == null) {
            return "";
        }
        try {
            return EntityUtils.toString(entity, StandardCharsets.UTF_8);
        } catch (ParseException e) {
            throw new IOException("解析响应体失败", e);
        }
    }
}
