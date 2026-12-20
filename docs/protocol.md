# 协议层差异：gzip / 请求头 / 转发头 / 原始协议

> 这是 [README](../README.md) 里"实测结论"的展开部分。表和断言的单一来源仍然是
> `e2e/src/test/resources/behavior-matrix.yaml`，改动容器行为会让 CI 失败。

## 1. gzip 压缩阈值

`server.compression.enabled=true`，Spring Boot 的 `min-response-size` 默认 2KB。

| 响应大小 | tomcat | jetty | undertow |
|---|---|---|---|
| 2047 字节 | 不压缩 | 不压缩 | 不压缩 |
| **2048 字节** | **gzip** | **gzip** | 不压缩 |
| 2049 字节 | gzip | gzip | gzip |

tomcat 与 jetty 是 `>= 2048`，undertow 是 `> 2048`，差一个字节。

## 2. 请求头超限时的状态码

`server.max-http-request-header-size: 32KB`，实测发送 64KB 请求头：

| 容器 | 状态码 |
|---|---|
| tomcat | 400 Bad Request |
| **jetty** | **431 Request Header Fields Too Large** |
| undertow | 400 Bad Request |

Jetty 用的是语义更准确的 431，另外两个是 400。

## 3. 其他

| 项 | tomcat | jetty | undertow |
|---|---|---|---|
| `Server` 响应头 | `spring-boot/tomcat` | `spring-boot/jetty` | `spring-boot/undertow` |
| keep-alive | `keep-alive-timeout: -1`（不限时） | 默认 | `always-set-keep-alive: true` + `Options.KEEP_ALIVE` |

## 4. 转发头（X-Forwarded-\*）

三个容器统一由 `common` 模块的 `ForwardedHeaderConfig` 注册 `ForwardedHeaderFilter` 处理，
`X-Forwarded-For` 的**第一个**值会写进 `request.getRemoteAddr()`，`X-Forwarded-Proto` 会写进 `request.getScheme()`。
可以通过 `/ip` 接口的 `X-Remote-Addr` / `X-Scheme` 响应头观察。

> ⚠️ Spring 的 `ForwardedHeaderFilter` **没有可信代理列表**，会无条件信任 `X-Forwarded-*`，
> 任何客户端都能伪造来源 IP。生产环境请改用容器原生的 remoteip 支持
> （Tomcat: `server.tomcat.remoteip.*`）来限制可信代理。

## 5. 原始协议

有些请求 JDK 自带的 HttpClient 造不出来，只能走裸 socket。

| 场景 | tomcat | jetty | undertow |
|---|---|---|---|
| `Transfer-Encoding: chunked` 请求体 | 200 | 200 | 200 |
| chunked 请求体带 trailer | 200 | 200 | 200 |
| 同时带 `Content-Length` 和 `Transfer-Encoding` | **200** | 400 | 400 |
| `Expect: 100-continue` 的中间响应 | 100 Continue | 100 Continue | 100 Continue |
| 带 `Upgrade: h2c` 头协商 | 101 | 101 | 101 |
| 直接发 HTTP/2 preface | settings | settings | **(无响应)** |

- **CL + TE 冲突只有 tomcat 收下了**。RFC 9112 规定这种请求必须拒绝，否则就是请求走私的入口；
  tomcat 是按 chunked 解析、忽略 `Content-Length`，jetty 和 undertow 直接 400。
- **h2c 只有 undertow 不认 preface**。`server.http2.enabled=true` 之后，
  tomcat 和 jetty 都回 SETTINGS 帧；undertow 只认 `Upgrade: h2c` 头，
  直接发 preface 它理都不理 —— Boot 里 undertow 的 HTTP/2 走的是 ALPN，只支持 TLS 上的 h2。

  Jetty 要有 `org.eclipse.jetty.http2:jetty-http2-server` 才能用 HTTP/2，这个依赖只在 `jetty` 模块里加。

**慢速请求的超时开关三家完全不通用**：

| 容器 | 属性 |
|---|---|
| tomcat | `server.tomcat.connection-timeout` |
| jetty | `server.jetty.connection-idle-timeout` |
| undertow | `server.undertow.options.socket.READ_TIMEOUT` |

通用的 `server.connection-timeout` 在 Boot 3.4.13 里**只对 reactive 栈生效**
（`ServerProperties.getConnectionTimeout()` 全仓库只有一个调用方：`NettyWebServerFactoryCustomizer`），
Servlet 容器上配了也没用。

undertow 那个 `server.undertow.no-request-timeout` 同样不生效：
Boot 把它写进 undertow 的 **server** option map，而 undertow 的 `HttpReadListener`
是从 **connection** option map 里读的，两边对不上，实测还是 undertow 自己的默认值 60000ms。
