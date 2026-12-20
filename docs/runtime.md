# 运行时行为：优雅停机与客户端矩阵

> 这是 [README](../README.md) 里"实测结论"的展开部分。表和断言的单一来源仍然是
> `e2e/src/test/resources/behavior-matrix.yaml`，改动容器行为会让 CI 失败。

## 8. 优雅停机

`server.shutdown` 默认 `graceful`。收到 SIGTERM 之后：

| 停机方式 | 在途请求 | tomcat | jetty | undertow |
|---|---|---|---|---|
| `graceful`（默认） | 跑完再退出 | 200 | 200 | 200 |
| `immediate` | 直接掐断 | 无响应 | 无响应 | 无响应 |

在途请求用 `/probe/slow?ms=3000` 制造，靠容器日志里的一行来同步"请求已经进到应用了"，
不靠固定 sleep 猜时机。停机等待的上限是 `spring.lifecycle.timeout-per-shutdown-phase`，默认 30s。

## 9. 客户端 × 容器矩阵

`httpclient` 模块里的两个样例已经重构成可复用的客户端类：

```java
MultipartResponse postMultipart(URI uri, String fileField, Path file, Map<String, String> textFields)
```

- `com.dyrnq.sbs.httpclient.HttpClient5MultipartClient`
- `com.dyrnq.sbs.okhttp.OkHttpMultipartClient`

两个类的签名和返回类型（`MultipartResponse(int status, String body)`）完全一样，
所以 e2e 能参数化地对三个容器各发一遍。

**结论：换客户端不改变结果。** 两个客户端在三个容器上都拿到 200，
文本字段都解成 `my_token中文`，落盘文件的 sha256 都和发过去的字节对得上，
两个客户端的响应体逐字节相同。

报文层面两家还是有差别的（e2e 里用一个只收不回的 socket 抓包看）：

| | HttpClient 5 | OkHttp |
|---|---|---|
| 请求的 Content-Type | `multipart/form-data; charset=ISO-8859-1; boundary=httpclient_boundary_<uuid>` | `multipart/form-data; boundary=<uuid>` |
| 文本 part 的 Content-Type | `text/plain; charset=UTF-8` | 不带 |
| 文件 part 的 Content-Type | `application/octet-stream` | `application/octet-stream` |
| 请求体分帧 | `Content-Length` | `Content-Length` |

两处值得注意：

- **HttpClient 5 在 multipart 整体上标了 `charset=ISO-8859-1`**，
  而它自己的文本 part 标的是 UTF-8。RFC 7578 没有规定 multipart 的整体 charset，
  服务端怎么理解各家不同 —— 这次三个容器都没被这个参数带偏，换个服务端就未必了。
- **OkHttp 的文本 part 根本不带 `Content-Type`**，但三个容器解出来的仍然是 `my_token中文`，
  说明服务端在 part 没声明字符集时默认按 UTF-8 处理。
  这也解释了为什么两个客户端的结果一模一样：字节是同一份 UTF-8 字节，区别只在"有没有写出来"。
