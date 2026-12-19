package com.dyrnq.sbs.multipart;

/**
 * multipart 上传的统一返回形状。
 *
 * <p>两个 HTTP 客户端（Apache HttpClient 5 和 OkHttp）用各自的库，
 * 但对外暴露同一种返回值，才能放进同一张「客户端 × 容器」对照表里比较。</p>
 *
 * @param status 响应状态码
 * @param body   响应体
 */
public record MultipartResponse(int status, String body) {
}
