package com.dyrnq.sbs.okhttp;

import com.dyrnq.sbs.multipart.MultipartResponse;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.Map;

/**
 * OkHttp 的 multipart 上传客户端。
 *
 * <p>和 {@code HttpClient5MultipartClient} 暴露同一个方法签名，
 * 两者可以放进同一张「客户端 × 容器」对照表里比较。</p>
 */
public final class OkHttpMultipartClient {

    /**
     * 客户端实例。
     *
     * <p>OkHttp 官方推荐复用单个实例，它内部有连接池和线程池。</p>
     */
    private static final OkHttpClient CLIENT = new OkHttpClient();

    private OkHttpMultipartClient() {
    }

    /**
     * 发一个 multipart 请求：若干文本字段 + 一个二进制文件字段。
     *
     * <p>文本字段只带 {@code Content-Disposition}，不带 {@code Content-Type}，
     * 这是 OkHttp 的 {@code addFormDataPart} 的行为，和 HttpClient 5 不一样。</p>
     *
     * @param uri        目标地址
     * @param fileField  文件字段名
     * @param file       要上传的文件
     * @param textFields 文本字段
     * @return 状态码和响应体
     */
    public static MultipartResponse postMultipart(URI uri, String fileField, Path file,
                                                   Map<String, String> textFields) throws IOException {
        MultipartBody.Builder builder = new MultipartBody.Builder().setType(MultipartBody.FORM);
        textFields.forEach((name, value) -> builder.addFormDataPart(name, value));
        builder.addFormDataPart(fileField, file.getFileName().toString(),
                RequestBody.create(file.toFile(), MediaType.parse("application/octet-stream")));

        Request request = new Request.Builder()
                .url(uri.toString())
                .post(builder.build())
                .build();

        try (Response response = CLIENT.newCall(request).execute()) {
            ResponseBody body = response.body();
            return new MultipartResponse(response.code(), body == null ? "" : body.string());
        }
    }
}
