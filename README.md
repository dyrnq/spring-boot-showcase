# spring-boot-showcase

[![E2E](https://github.com/dyrnq/spring-boot-showcase/actions/workflows/e2e.yml/badge.svg)](https://github.com/dyrnq/spring-boot-showcase/actions/workflows/e2e.yml)

一套跑在 **Spring Boot 3.4.13** 上的容器行为对照实验。

同一份业务代码分别挂在 **Tomcat / Jetty / Undertow** 三种嵌入式容器上启动，配合 Nginx 反向代理与 mitmproxy 抓包，
用来观察三种容器在协议细节上的真实差异：压缩阈值、keep-alive 行为、请求头上限、multipart 解析、转发头处理，
以及用**差分测试**（同一份随机畸形请求打三个容器，比对状态码）撞出来的那些边角。

> 这是一个**实验床**，不是业务应用。所有代码都写在能跑通的前提下，没有做过生产级加固。

---

## 模块结构

| 模块 | 角色 | 产物 | 默认端口 |
|---|---|---|---|
| `spring-boot-showcase-parent` | 父 POM，Boot 3.4.13 / JDK 17 | pom | — |
| `common` | 全部业务代码：Controller / DTO / Service / 文件存储 | 普通 jar | — |
| `tomcat` | 容器 A | 可执行 fat jar | 14582 |
| `jetty` | 容器 B（排除 tomcat starter） | 可执行 fat jar | 14581 |
| `undertow` | 容器 C（排除 tomcat starter）+ Undertow 专属调优 | 可执行 fat jar | 14583 |
| `httpclient` | HttpClient5 / OkHttp4 两个 multipart 客户端样例 | 普通 jar | — |
| `e2e` | 端到端测试，真实启动上面三个容器的可执行 jar | 仅测试 | 随机端口 |

三个容器模块的代码**完全一致**（各只有一个 `App.java`），差异全部来自 `application.yml` 与容器 starter 依赖。
这是这个项目能做公平对比的前提。

`common` 里的 `spring-boot-starter-web` 声明为 `provided`：容器由使用方决定，`common` 不该替别人选。

```
spring-boot-showcase
├── common/          # 业务代码（三个容器共用）
├── tomcat/          # 容器 A
├── jetty/           # 容器 B
├── undertow/        # 容器 C
├── httpclient/      # 客户端样例
├── e2e/             # 端到端测试
├── scripts/         # 手工验证脚本 + 测试用 html 页面
└── uploads/         # 文件存储目录（运行时生成，已在 .gitignore 中）
```

---

## 快速开始

```bash
# 打包全部模块
./mvnw clean package -DskipTests

# 跑端到端测试（会真实启动三个容器，约 3 分钟）
./mvnw clean verify

# 只跑某一个容器
./mvnw clean verify -pl e2e -am -De2e.container=undertow

# 单独启动某个容器
java -jar tomcat/target/tomcat-0.0.1-SNAPSHOT.jar
java -jar jetty/target/jetty-0.0.1-SNAPSHOT.jar
java -jar undertow/target/undertow-0.0.1-SNAPSHOT.jar
```

> `e2e` 模块依赖 tomcat/jetty/undertow 三个模块，所以必须跑到 `verify` 阶段，
> 否则它们的可执行 jar 还没打出来，测试找不到 jar。用 `mvn test -pl e2e` 会直接报依赖找不到。

---

## 接口清单

| 端点 | 方法 | 参数绑定 | 验证点 |
|---|---|---|---|
| `/get` | GET | — | 基本链路，固定 JSON 响应 |
| `/post` | POST | `@RequestBody RequestDTO<RequestData>` | JSON 请求体；缺 `data` 字段返回 400 |
| `/hello/{length}` | GET | `@PathVariable int` | 返回 length 个 `0`，用于探测**压缩阈值** |
| `/user/add` | POST | `@ModelAttribute` | form-urlencoded 与 multipart 表单，含中文 |
| `/user/add-body` | POST | `@RequestBody` | JSON 请求体 |
| `/ip` | GET | — | 回显 `X-Forwarded-For/Proto`，并回写自定义头，供 Nginx `proxy_hide_header` 验证 |
| `/upload` | POST | `@RequestParam("file")` | 文件落盘到 `uploads/`，同名报错 |
| `/files` | GET | — | 文件列表 |
| `/files/{filename}` | GET | `@PathVariable` | 下载文件 |
| `/files/{filename}` | DELETE | `@PathVariable` | 删除文件 |
| `/upload-part` | POST | `@RequestPart` ×3 | `token` / `sign` 文本 part + `file` 文件 part，返回 sha256 |
| `/upload-part-json` | POST | `@RequestPart` ×2 | `json` part（`application/json`）+ `file` part |
| `/probe/text/{size}` | GET | `@PathVariable int` | 返回 size 字节 `text/plain`，探测**压缩 mime-types** |
| `/probe/binary/{size}` | GET | `@PathVariable int` | 返回 size 字节 `application/octet-stream`，同上 |
| `/probe/etag/{size}` | GET | `@PathVariable int` | 带 `ETag` / `Last-Modified`，探测**条件请求 304** |
| `/probe/slow?ms=N` | GET | `@RequestParam int` | 睡 N 毫秒再返回，用来制造**优雅停机**的在途请求 |
| `/probe/boom` | GET | — | 故意抛异常，探测**错误响应体**里带不带 message 和堆栈 |

响应体统一为 `ResponseDTO<T>`：

```json
{ "metaData": "success", "data": { "field1": "get", "field2": 1 } }
```

---

## 实测结论：三种容器的差异

以下数据由 `e2e` 模块实测得出，并已固化成断言（改动容器行为会导致 CI 失败）。

### 行为矩阵

这张表由 `e2e/src/test/resources/behavior-matrix.yaml` 生成，**代码里的断言也从同一份文件取值** ——
只改了一处、忘了另一处，CI 会失败。表里的数字都是实测值，不是"教科书预期"。

<!-- matrix:begin -->
| 场景 | tomcat | jetty | undertow | 说明 |
|---|---|---|---|---|
| gzip 压缩阈值（能被压缩的最小响应字节数） | 2048 | 2048 | 2049 | undertow 是 > 2048，差一个字节 |
| 请求头超过 32KB 上限时的状态码 | 400 | 431 | 400 | Jetty 用语义更准的 431 |
| part 头超过 512 字节时的状态码 | 413 | 200 | 200 | 只有 tomcat 限制 part 头长度 |
| application/json 响应会被 gzip 压缩 | true | true | true | 三家一致 |
| text/plain 响应会被 gzip 压缩 | true | true | true | 三家一致 |
| application/octet-stream 响应会被 gzip 压缩 | false | false | false | 不在默认白名单里，三家一致 |
| 压缩响应怎么分帧 | chunked | content-length | chunked | jetty 压完再发，另两个边压边发 |
| 压缩响应里的 Vary 头 | accept-encoding | Accept-Encoding | (没有) | undertow 不发 Vary，缓存会串味 |
| 条件请求命中时的状态码 | 304 | 304 | 304 | 三家一致 |
| 304 响应会带 Content-Length 头 | false | true | false | 只有 jetty 会补 Content-Length: 0 |
| 请求没有映射的路径时的状态码 | 404 | 404 | 404 | 三家一致 |
| 请求没有映射的路径时的响应 Content-Type | application/json | application/json | application/json | 走的是 Spring 的错误页，不是容器自己的 |
| HTTP/1.1 请求缺少 Host 头时的状态码 | 400 | 400 | 400 | 三家一致 |
| 请求行里有三个 token 时的状态码 | 400 | 400 | 400 | 三家一致 |
| 头名里带空格时的状态码 | 400 | 400 | 200 | undertow 宽松解析，把带空格的头名放过去了 |
| 16KB 的 URI 时的状态码 | 200 | 200 | 200 | 没有单独的 URI 长度限制 |
| 请求 //get 时的状态码 | 404 | 400 | 404 | jetty 直接拒 // 开头的路径，另两个交给 Spring 匹配不上 |
| 请求 /a/../get 时的状态码 | 404 | 404 | 404 | 三家都不折叠 ..，路径原样交给 Spring |
| 请求 /%2e%2e/get 时的状态码 | 400 | 400 | 404 | tomcat / jetty 解出 .. 后直接拒，undertow 不管 |
| 请求 /%2e/get 时的状态码 | 404 | 400 | 404 | jetty 的 URI 合规检查更严，单个 %2e 也拒 |
| 请求 /get;jsessionid=abc 时的状态码 | 200 | 200 | 200 | 三家一致，;jsessionid= 被剥掉 |
| 请求 /get\\ 时的状态码 | 400 | 400 | 400 | 三家一致 |
| 请求 /files/%2e 时的状态码 | 400 | 400 | 400 | %2e 会被解成 .，指向 uploads 目录本身 |
| 删除 /files/%2e 时的状态码 | 400 | 400 | 400 | 修之前会把整个 uploads 目录删掉，见 issue #7 |
| 请求 /files/..%2f..%2fetc%2fpasswd 时的状态码 | 400 | 400 | 400 | 三家一致 |
| 优雅停机时在途请求的状态码 | 200 | 200 | 200 | 三家一致，都会等在途请求跑完 |
| 立即停机时在途请求的状态码 | 0 | 0 | 0 | 请求被掐断，客户端拿不到响应（0 表示没有响应） |
| 用 Transfer-Encoding: chunked 发送请求体时的状态码 | 200 | 200 | 200 | 三家一致 |
| chunked 请求体带 trailer 时的状态码 | 200 | 200 | 200 | 三家一致，trailer 本身被忽略 |
| 同时带 Content-Length 和 Transfer-Encoding 时的状态码 | 200 | 400 | 400 | 只有 tomcat 收下了冲突请求（按 chunked 解析，忽略 CL） |
| Expect: 100-continue 的中间响应 | 100 Continue | 100 Continue | 100 Continue | 三家都先回 100 再收 body |
| Expect: 100-continue 之后的最终状态码 | 200 | 200 | 200 | 三家一致 |
| 带 Upgrade: h2c 头协商时的状态码 | 101 | 101 | 101 | 三家都认 Upgrade 头 |
| 直接发 HTTP/2 preface 的结果 | settings | settings | (无响应) | undertow 只认 Upgrade 头，不认 preface |
| boundary 不带引号时的状态码 | 200 | 200 | 200 | RFC 7578 允许这么写，三家一致 |
| boundary 带引号时的状态码 | 200 | 200 | 200 | 三家一致 |
| 文件内容里含 boundary 字符串时的状态码 | 200 | 200 | 200 | 不是分隔符（分隔符前面得有 CRLF），三家一致 |
| 文件内容里含完整分隔符时的状态码 | 400 | 400 | 400 | 被当成新 part 的开头，后面就没有结束 boundary 了 |
| 空文件 part 时的状态码 | 200 | 200 | 200 | 三家一致，存下一个 0 字节的文件 |
| 字段 part 在前、文件 part 在后时的状态码 | 200 | 200 | 200 | 三家一致 |
| 文件 part 在前、字段 part 在后时的状态码 | 200 | 200 | 200 | 三家一致 |
| 缺结束 boundary 时的状态码 | 400 | 400 | 400 | 三家一致，body 不完整 |
| 用 filename*= (RFC 5987) 传文件名时的状态码 | 200 | 200 | 200 | 三家一致 |
| filename*= 传中文名时解出来的文件名 | 中文名.txt | 中文名.txt | 中文名.txt | 三家都按 RFC 5987 解码 |
| 重复 Content-Disposition 时选中的文件名 | dup.txt | dup.txt | other-dup.txt | undertow 取最后一个，tomcat / jetty 取第一个 |
| part 缺 Content-Type 时的状态码 | 200 | 200 | 200 | 三家一致 |
| part 头名小写时的状态码 | 200 | 200 | 200 | 头名大小写不敏感，三家一致 |
| part 带 Content-Encoding: gzip 时的状态码 | 200 | 200 | 200 | 三家一致 |
| gzip 的 part 落盘后有没有被解压 | false | false | false | 三家都原样存盘，Content-Encoding 不影响落盘内容 |
| 第一次上传某个文件名时的状态码 | 200 | 200 | 200 | 三家一致 |
| 重复上传同名文件时的状态码 | 417 | 417 | 417 | 是应用层行为：save() 拷贝时不覆盖同名文件，撞上 FileAlreadyExistsException |
| HttpClient 5 上传 multipart 时的状态码 | 200 | 200 | 200 | 三家一致 |
| OkHttp 上传 multipart 时的状态码 | 200 | 200 | 200 | 三家一致 |
| HttpClient 5 的文本字段被解出来是什么 | my_token中文 | my_token中文 | my_token中文 | 文本 part 标了 charset=UTF-8，三家都解对了 |
| OkHttp 的文本字段被解出来是什么 | my_token中文 | my_token中文 | my_token中文 | 文本 part 根本没带 Content-Type，Spring 仍按 UTF-8 解 |
| 两个客户端的响应体完全一致 | true | true | true | 换客户端不改变结果 |
| HttpClient 5 的文本 part 带的 Content-Type | text/plain; charset=UTF-8 | text/plain; charset=UTF-8 | text/plain; charset=UTF-8 | 和容器无关 |
| OkHttp 的文本 part 带的 Content-Type | (没有) | (没有) | (没有) | 和容器无关；Spring 默认按 UTF-8 解，所以结果一样 |
| HttpClient 5 的文件 part 带的 Content-Type | application/octet-stream | application/octet-stream | application/octet-stream | 和容器无关 |
| OkHttp 的文件 part 带的 Content-Type | application/octet-stream | application/octet-stream | application/octet-stream | 和容器无关 |
| HttpClient 5 的请求体怎么分帧 | content-length | content-length | content-length | 和容器无关 |
| OkHttp 的请求体怎么分帧 | content-length | content-length | content-length | 和容器无关 |
| HttpClient 5 发的 Content-Type | multipart/form-data; charset=ISO-8859-1; boundary=httpclient_boundary_<uuid> | multipart/form-data; charset=ISO-8859-1; boundary=httpclient_boundary_<uuid> | multipart/form-data; charset=ISO-8859-1; boundary=httpclient_boundary_<uuid> | 整体 charset 是 ISO-8859-1，boundary 带前缀 |
| OkHttp 发的 Content-Type | multipart/form-data; boundary=<uuid> | multipart/form-data; boundary=<uuid> | multipart/form-data; boundary=<uuid> | 不带 charset，boundary 就是一个裸 UUID |
| 请求行里 URI 为空时的状态码 | 0 | 505 | 400 | tomcat 按 HTTP/0.9 回了一段没有状态行的正文，这里记成 0 |
| 请求行没写协议版本时的状态码 | 0 | 505 | 400 | 同样是 tomcat 认 HTTP/0.9，jetty 回 505 |
| 请求行写 HTTP/2.0 时的状态码 | 505 | 426 | 400 | jetty 用 426 Upgrade Required |
| 请求行写 HTTP/1.2 时的状态码 | 505 | 505 | 400 | 只有 undertow 用 400 |
| 请求行写 HTTP/0.9 时的状态码 | 505 | 505 | 200 | undertow 照着 HTTP/0.9 把请求处理了 |
| 请求行的协议版本乱写时的状态码 | 400 | 505 | 400 | jetty 回 505 Unknown Version |
| 请求行前面多了一个空行时的状态码 | 200 | 200 | 400 | undertow 不跳空行，另两个跳过去照常处理 |
| URI 超过 32KB 上限时的状态码 | 400 | 414 | 400 | jetty 用语义更准的 414 URI Too Long |
| 请求 OPTIONS * 时的状态码 | 200 | 404 | 500 | 只有 tomcat 认星号形式 |
| 请求 /get#fragment 时的状态码 | 400 | 200 | 400 | jetty 把 fragment 剥掉了，tomcat / undertow 直接拒 |
| 头名为空时的状态码 | 400 | 400 | 200 | undertow 宽松解析，把空头名放过去了 |
| 头行没有冒号时的状态码 | 400 | 400 | 200 | undertow 宽松解析 |
| 头名带尾随空格时的状态码 | 400 | 400 | 200 | undertow 宽松解析 |
| Transfer-Encoding 写了两遍 chunked 时的状态码 | 400 | 400 | 200 | 只有 undertow 收下了 |
| Transfer-Encoding 写了容器不认识的编码时的状态码 | 501 | 400 | 200 | tomcat 回 501 Not Implemented，undertow 直接忽略这个头 |
| 头值用老式折行时的状态码 | 200 | 400 | 200 | jetty 不支持折行 |
| multipart 的 boundary 参数是空时的状态码 | 400 | 400 | 500 | undertow 直接 500 |
| 文件内容里藏了分隔符且后面跟着 part 头时的状态码 | 400 | 200 | 400 | jetty 把藏起来的分隔符当成真的第二个 part（内容为空），另两个判整个请求失败 |
| multipart 的 Content-Length 比实际长度大时的状态码 | 200 | 400 | 400 | tomcat 收下并落盘，jetty / undertow 判请求不完整 |
| part 头里有一行没有冒号时的状态码 | 200 | 400 | 400 | 只有 tomcat 忽略那一行 |
| multipart 的子类型写成 multipart/mixed 时的状态码 | 200 | 400 | 400 | 只有 tomcat 收 mixed |
| multipart 的 boundary 参数名大写时的状态码 | 200 | 400 | 400 | 只有 tomcat 认 BOUNDARY= |
| 32 个并发请求的状态码 | 200 | 200 | 200 | 三家一致，响应体也逐字节相同 |
| 同一连接上连续处理几个请求后被断开 | 200 | 没断 | 没断 | tomcat 模块的 application.yml 里配了 max-keep-alive-requests: 200；没断 = 探测 300 个都还在用 |
| 线程池打满、队列上限为 1 时多出来的请求 | 有请求被掐断 | 有请求被掐断 | 全部成功 | 被掐断的请求一个字节都收不到（不是 503）；undertow 没有队列上限这个开关 |
| 连接数上限配成 2 时最多同时处理几个请求 | 2 | 2 | 3 | tomcat / jetty 限住了，超出的连接排队等；undertow 没有这个开关 |
| 留一条空闲的 keep-alive 连接时最多同时处理几个请求 | 1 | 1 | 2 | 空闲连接也占名额；undertow 没有连接数上限 |
| 有一个请求头只发了一半时，其它请求的状态码 | 200 | 200 | 200 | 三家一致，半截请求头不占别人的名额 |
| 优雅停机时 20 条在途请求的状态码 | 200 | 200 | 200 | 三家一致，都会等在途请求跑完 |
<!-- matrix:end -->

下面几节展开讲这些差异的成因。

### 1. gzip 压缩阈值

`server.compression.enabled=true`，Spring Boot 的 `min-response-size` 默认 2KB。

| 响应大小 | tomcat | jetty | undertow |
|---|---|---|---|
| 2047 字节 | 不压缩 | 不压缩 | 不压缩 |
| **2048 字节** | **gzip** | **gzip** | 不压缩 |
| 2049 字节 | gzip | gzip | gzip |

tomcat 与 jetty 是 `>= 2048`，undertow 是 `> 2048`，差一个字节。

### 2. 请求头超限时的状态码

`server.max-http-request-header-size: 32KB`，实测发送 64KB 请求头：

| 容器 | 状态码 |
|---|---|
| tomcat | 400 Bad Request |
| **jetty** | **431 Request Header Fields Too Large** |
| undertow | 400 Bad Request |

Jetty 用的是语义更准确的 431，另外两个是 400。

### 3. 其他

| 项 | tomcat | jetty | undertow |
|---|---|---|---|
| `Server` 响应头 | `spring-boot/tomcat` | `spring-boot/jetty` | `spring-boot/undertow` |
| keep-alive | `keep-alive-timeout: -1`（不限时） | 默认 | `always-set-keep-alive: true` + `Options.KEEP_ALIVE` |

### 4. 转发头（X-Forwarded-\*）

三个容器统一由 `common` 模块的 `ForwardedHeaderConfig` 注册 `ForwardedHeaderFilter` 处理，
`X-Forwarded-For` 的**第一个**值会写进 `request.getRemoteAddr()`，`X-Forwarded-Proto` 会写进 `request.getScheme()`。
可以通过 `/ip` 接口的 `X-Remote-Addr` / `X-Scheme` 响应头观察。

> ⚠️ Spring 的 `ForwardedHeaderFilter` **没有可信代理列表**，会无条件信任 `X-Forwarded-*`，
> 任何客户端都能伪造来源 IP。生产环境请改用容器原生的 remoteip 支持
> （Tomcat: `server.tomcat.remoteip.*`）来限制可信代理。

### 5. multipart 解析

| 场景 | tomcat | jetty | undertow |
|---|---|---|---|
| 超出 `max-file-size` | 413 | 413 | 413 |
| 上传传到一半断开 | 400 | 400 | 400 |
| part 头超过 512 字节 | **413** | 200 | 200 |
| `Content-Transfer-Encoding: base64` 的 part | 不解码，原样落盘 | 不解码，原样落盘 | **解码后落盘** |

两处值得注意的差异：

- **base64 编码的 part 只有 undertow 会解码**。undertow 落盘的是解码后的内容，
  sha256 和原文件一致；tomcat / jetty 不认 `Content-Transfer-Encoding`，
  落盘的是 base64 文本本身，sha256 自然对不上。
- **part 头长度上限只有 tomcat 有**，而且只有 512 字节，jetty 和 undertow 完全不限制。

  这个上限在 **Tomcat 10.1.50**（Boot 3.4.13 带来的版本）被收紧了：
  之前（10.1.36）是 `MultipartStream.HEADER_PART_SIZE_MAX = 10240` 字节，
  改成 `FileUploadBase.DEFAULT_PART_HEADER_SIZE_MAX = 512`。
  超限时抛的异常也变了：

  | | Tomcat 10.1.36 | Tomcat 10.1.50 |
  |---|---|---|
  | 上限 | 10240 字节 | **512 字节** |
  | 异常 | `MultipartStream$MalformedStreamException` | `SizeLimitExceededException` |
  | Spring 归类 | `MultipartException` → 400 | `MaxUploadSizeExceededException` → **413** |

  Spring 的 `StandardMultipartHttpServletRequest#handleParseFailure` 是按**异常消息文本**判断的
  （消息里同时出现 "exceed" 和 "size" 就当成超限），所以 Tomcat 换成 `SizeLimitExceededException`
  之后，这个场景的状态码从 400 变成了 413。

  Spring Boot 3.4.13 同时新增了对应的配置项，可以把上限调回去。
  这两个属性只对 tomcat 生效（jetty / undertow 没有对应的限制）：

  ```yaml
  server:
    tomcat:
      max-part-header-size: 64KB   # part 头上限，默认 512B
      max-part-count: 50           # part 个数上限，默认 50
  ```

  实测（Boot 3.4.13 / Tomcat 10.1.50）：

  | 配置 | 行为 |
  |---|---|
  | 默认 | part 头总长 408 字节 → 200，508 字节 → 413；50 个 part → 解析成功，51 个 part → 解析阶段被拒 |
  | `max-part-header-size: 64KB` | 20KB 的 part 头 → 200 |
  | `max-part-count: 100` | 99 个 part → 解析成功，101 个 part → 解析阶段被拒 |

> 修复前这两个场景在容器之间是不一致的：undertow 会把"上传被截断"报成 **500**，
> tomcat 会把"part 头超限"报成 **500**。现在由 `common` 里的 `MultipartExceptionAdvice`
> 统一收敛成 400 / 413，三个容器的对外表现一致。

### 6. multipart 边界场景

除了上面那几个错误处理场景，还有一批"写法上有点怪但未必错"的 multipart 写法：

| 场景 | tomcat | jetty | undertow |
|---|---|---|---|
| boundary 不带引号 | 200 | 200 | 200 |
| boundary 带引号 | 200 | 200 | 200 |
| 文件内容里含 boundary 字符串 | 200 | 200 | 200 |
| 文件内容里含完整分隔符 | 400 | 400 | 400 |
| 空文件 part | 200 | 200 | 200 |
| 字段 part 在前、文件 part 在后 | 200 | 200 | 200 |
| 文件 part 在前、字段 part 在后 | 200 | 200 | 200 |
| 缺结束 boundary | 400 | 400 | 400 |
| `filename*=`（RFC 5987）传中文名 | 200 | 200 | 200 |
| part 缺 `Content-Type` | 200 | 200 | 200 |
| part 头名小写 | 200 | 200 | 200 |
| `Content-Encoding: gzip` 的 part | 200 | 200 | 200 |
| 重复上传同名文件 | 417 | 417 | 417 |

唯一有分歧的是**重复 `Content-Disposition`**：tomcat / jetty 取第一个，undertow 取最后一个。
同一个 part 上写两个 `Content-Disposition` 头，RFC 7578 没说该怎么办，三家各行其是。

另外三点：

- **文件内容里含完整分隔符会被当成新 part 的开头**（`--boundary` 前面得有 CRLF 才算分隔符，
  所以光有 boundary 字符串没事）。解析到一半发现后面没有结束 boundary，三家都报 400。
- **`Content-Encoding: gzip` 的 part 三家都原样落盘**，不解压 ——
  落盘内容的 sha256 和 gzip 之后的一致，和原文不一致。
- **重复上传同名文件返回 417**，这是应用层行为不是容器行为：`/upload` 走的 `save()`
  拷贝时不覆盖同名文件，第二次撞上 `FileAlreadyExistsException`，
  落到 controller 的兜底分支就是 417（`/upload-part` 走的 `store()` 会覆盖，返回 200）。

### 7. 原始协议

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

### 8. 优雅停机

`server.shutdown` 默认 `graceful`。收到 SIGTERM 之后：

| 停机方式 | 在途请求 | tomcat | jetty | undertow |
|---|---|---|---|---|
| `graceful`（默认） | 跑完再退出 | 200 | 200 | 200 |
| `immediate` | 直接掐断 | 无响应 | 无响应 | 无响应 |

在途请求用 `/probe/slow?ms=3000` 制造，靠容器日志里的一行来同步"请求已经进到应用了"，
不靠固定 sleep 猜时机。停机等待的上限是 `spring.lifecycle.timeout-per-shutdown-phase`，默认 30s。

### 9. 客户端 × 容器矩阵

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

---

### 10. 配置属性支持矩阵

`server.*` 里的配置，**元数据里有 ≠ 真的能用**。这张表由
`e2e/src/test/resources/property-matrix.yaml` 生成，**代码里的断言也从同一份文件取值**。

结论只有三种：

| 结论 | 意思 |
|---|---|
| 生效 | 配了以后可观测的行为确实变了 |
| 无效 | 容器正常起来了，但这条配置没有改变任何行为 |
| 起不来 | 容器直接启动失败 |

<!-- properties:begin -->
| 配置属性 | 作用范围 | tomcat | jetty | undertow | 验证方式 |
|---|---|---|---|---|---|
| `server.server-header` | 通用 | 生效 | 生效 | 生效 | 看响应里的 Server 头 |
| `server.error.include-message` | 通用 | 生效 | 生效 | 生效 | 500 响应体里带不带异常消息 |
| `server.error.include-stacktrace` | 通用 | 生效 | 生效 | 生效 | 500 响应体里带不带堆栈 |
| `server.error.whitelabel.enabled` | 通用 | 生效 | 生效 | 生效 | 404 是 Boot 的白页还是容器自己的错误页 |
| `server.compression.enabled` | 通用 | 生效 | 生效 | 生效 | 带上 Accept-Encoding: gzip 之后响应有没有被压 |
| `server.servlet.context-path` | 通用 | 生效 | 生效 | 生效 | 所有路径挪到 /sbs 下面 |
| `server.max-http-request-header-size` | 通用 | 生效 | 生效 | 生效 | 发一个 4KB 的请求头，看还在不在 |
| `server.tomcat.max-http-form-post-size` | 仅 tomcat | 生效 | 无效 | 无效 | 发一个 64KB 的表单，看参数还在不在 |
| `server.jetty.max-http-form-post-size` | 仅 jetty | 无效 | 生效 | 无效 | 发一个 64KB 的表单，看参数还在不在 |
| `server.undertow.max-http-post-size` | 仅 undertow | 无效 | 无效 | 生效 | 发一个 64KB 的表单，看参数还在不在 |
| `server.max-http-post-size` | 通用（Boot 3.4 已废弃） | 无效 | 无效 | 无效 | 属性已被删掉，配了也没人读 |
| `server.tomcat.max-http-post-size` | 仅 tomcat（Boot 3.4 已废弃） | 无效 | 无效 | 无效 | 属性已被删掉，配了也没人读 |
| `server.jetty.max-http-post-size` | 仅 jetty（Boot 3.4 已废弃） | 无效 | 无效 | 无效 | 属性已被删掉，配了也没人读 |
| `server.tomcat.max-part-header-size` | 仅 tomcat | 生效 | 无效 | 无效 | part 头上限，超了就拒 |
| `server.tomcat.max-part-count` | 仅 tomcat | 生效 | 无效 | 无效 | part 个数上限，超了就拒 |
| `server.jetty.max-form-keys` | 仅 jetty | 无效 | 生效 | 无效 | 表单参数个数上限，超了就拒 |
| `server.undertow.max-parameters` | 仅 undertow | 无效 | 无效 | 生效 | 表单参数个数上限，超了就拒 |
| `server.tomcat.connection-timeout` | 仅 tomcat | 生效 | 无效 | 无效 | 空连接多久被掐断 |
| `server.jetty.connection-idle-timeout` | 仅 jetty | 无效 | 生效 | 无效 | 空连接多久被掐断 |
| `server.undertow.no-request-timeout` | 仅 undertow | 无效 | 无效 | 生效 | 空连接多久被掐断 |
| `server.connection-timeout` | 通用（Boot 3.4 已废弃） | 无效 | 无效 | 无效 | 属性已被删掉，配了也没人读 |
| `server.max-http-header-size` | 通用（Boot 3.4 已废弃） | 无效 | 无效 | 无效 | 属性已被删掉，配了也没人读 |
| `server.servlet.context-path（值不合法）` | 通用 | 起不来 | 起不来 | 起不来 | 少了开头的斜杠，容器直接启动失败 |
<!-- properties:end -->

每条属性都是"带着这条配置起一次容器，再发一个能暴露差异的请求"量出来的，
表里没有一行是照着文档抄的。几条值得记的：

**1. Boot 3.4 删掉的属性，配了既不报错也没用。**
`server.max-http-post-size`、`server.tomcat.max-http-post-size`、`server.jetty.max-http-post-size`、
`server.max-http-header-size`、`server.connection-timeout` 在 `spring-configuration-metadata.json` 里
还留着，但都标了 `deprecation.level: error`；实际上 `ServerProperties` 里已经没有对应的字段了，
Boot 直接不读它们 —— 容器照常启动，行为一点没变。

> 也就是说 `deprecation.level: error` **不会**让应用起不来。
> 想发现配错了，只能靠 `spring-boot-properties-migrator` 或者自己盯启动日志。

**2. 同一条"限制表单大小"的配置，三个容器的表现完全不同。**
分别配上 `server.tomcat.max-http-form-post-size` / `server.jetty.max-http-form-post-size` /
`server.undertow.max-http-post-size`，都设成 1KB，然后发一个 64KB 的表单：

| | tomcat | jetty | undertow |
|---|---|---|---|
| 状态码 | 200 | 400 | 400 |
| 表单参数 | 被静默丢掉（`name` 变成 null） | 请求被拒 | 请求被拒（空响应体） |

Tomcat 走的是 `Request.parseParameters()` 里的 `POST_TOO_LARGE` 分支：
它只是**不再解析参数**，请求本身照样走完 —— 状态码还是 200，只是参数全成了 null。
应用层如果不做校验，很容易把这种"参数没了"的请求当成正常请求处理。

**3. `server.error.whitelabel.enabled=false` 换掉的是错误页，三个容器换法还不一样。**

| | 状态码 | 响应体 |
|---|---|---|
| tomcat | 404 | Tomcat 自己的错误页（`HTTP Status 404 – Not Found`） |
| jetty | 404 | Jetty 自己的错误页 |
| undertow | **500** | **空响应体** |

三家都不再返回 Boot 的白页（`<h1>Whitelabel Error Page</h1>`）。
注意 undertow 这里连状态码都变了 —— 白页关掉之后它给的是 500 而不是 404，
响应体还是空的，容器日志里也找不到任何异常。

**4. `server.server-header` 三家都照改** —— 不只是 tomcat。

**5. 三个超时开关的语义不一样，探针必须挑对。**

| 属性 | 掐的是哪种连接 |
|---|---|
| `server.tomcat.connection-timeout` | 空连接和半截请求头都掐 |
| `server.jetty.connection-idle-timeout` | 空连接和半截请求头都掐 |
| `server.undertow.no-request-timeout` | **只掐空连接**，发了一半请求头它不掐 |

所以这张矩阵里的探针是"连上之后什么都不发"，而不是"发一半请求头"。

**6. 配错了值，三家都是 Boot 自己抛的异常，容器根本没起来。**
`server.servlet.context-path=sbs`（少了开头的斜杠）→ 三个容器都报
`ContextPath must start with '/' and not end with '/'`，报错的地方是 Boot，不是容器。

**7. 转发头那几条属性在这个实验里测不出来。**
`server.forward-headers-strategy` / `server.use-forward-headers` 走的是容器原生的转发头处理，
但 `common` 模块注册了 `ForwardedHeaderFilter`（对 `/*` 生效，无条件信任 `X-Forwarded-*`），
它先把 scheme / host / remoteAddr 改掉了，容器的原生实现根本轮不到上场。
要测容器的原生行为，得另建一个不带这个 filter 的"裸容器"对照组。

---

### 11. 差分测试：同一份畸形请求打三个容器

前面 10 节都是"**先想好一个场景，再去测**" —— 能覆盖的是已经想到的差异。
差分测试反过来：**先打，再想**。

三件事必须同时成立，这个测试才有意义：

| 前提 | 做法 | 不这么做会怎样 |
|---|---|---|
| 同一份字节 | 一个 socket 写出去的字节，三个容器收到的一模一样 | 比的就不是容器，是客户端 |
| 固定 seed | `java.util.Random` 用固定种子，同一个 seed 必然生成同一批请求 | 发现了问题也没法复现 |
| 完整记录 | 每条差异带着原始请求字节（base64）落盘 | 只能靠运气复现 |

**请求怎么造**：三族轮流来 —— `multipart`（边界怎么写）、`header`（请求头互相冲突）、
`request-line`（请求行本身畸形），族内随机挑一种畸形方式、再随机改几个参数。
**随机的是参数，不是畸形种类** —— 这样发现的新差异能追到具体是哪一种畸形引起的，
而不是"某个随机请求出了怪事"。

**什么算一条发现**：三个状态码不全相等，或者出现了 5xx / 压根没拿到响应。
判定只看状态码：响应体三家本来就长得不一样（Tomcat 是 HTML 错误页、
Jetty 和 undertow 走 Spring 的 JSON 错误页），比响应体只会淹掉真正的差异。

**当前结果**（seed `20241220`，5000 轮 = 15000 个请求，约 26 秒）：

| 签名（tomcat/jetty/undertow） | 什么请求 | 差在哪 |
|---|---|---|
| `400/200/400` | 文件内容里藏了一整行分隔符、后面跟着一个像样的 part 头；请求目标带 fragment | jetty 把藏起来的分隔符当成真的第二个 part（内容为空）收下了 |
| `400/400/200` | 头名带空格 / 头名为空 / 头名带尾随空格 / 头行没有冒号 / `Transfer-Encoding: chunked, chunked` | undertow 宽松解析，都放过去了 |
| `0/505/400` | URI 为空、或者压根没写协议版本 | tomcat 按 HTTP/0.9 回了一段没有状态行的正文 |
| `404/400/404` | 请求 `//get` | jetty 的 URI 合规检查更严 |
| `505/426/400` | 请求行写 `HTTP/2.0` | jetty 回 426 Upgrade Required，另两个各回各的 |
| `400/400/500` | multipart 的 `boundary` 参数是空的 | undertow 直接 500 |
| `400/400/404` | 请求 `/%2e%2e/get` | undertow 不做路径合规检查 |
| `501/400/200` | `Transfer-Encoding` 写了容器不认识的编码 | undertow 直接忽略这个头 |
| `505/505/400` | 请求行写 `HTTP/1.2` | undertow 用 400 |
| `200/400/400` | multipart 的 `Content-Length` 对不上 / part 头没冒号 / `multipart/mixed` / `BOUNDARY=` / `Content-Length` 和 `Transfer-Encoding` 冲突 | 只有 tomcat 收下了 |
| `200/404/500` | `OPTIONS *` | 只有 tomcat 认星号形式 |
| `400/431/400` | 请求头超过 32KB | jetty 用语义更准的 431 |
| `200/400/200` | 头值用老式折行 | jetty 不支持折行 |
| `400/505/400` | 请求行写 `HTTP/x.y` | jetty 回 505 Unknown Version |
| `200/200/400` | 请求行前面多了一个空行 | undertow 不跳空行 |
| `505/505/200` | 请求行写 `HTTP/0.9` | undertow 照着 HTTP/0.9 把请求处理了 |
| `400/414/400` | URI 超过长度上限 | jetty 用语义更准的 414 |

**新差异怎么变成回归保护**：每条发现都必须登记在
`e2e/src/test/resources/fuzz-known-differences.yaml` 里，没登记的会让 CI 变红；
登记时还要写清楚**为什么**三家不一样。

这份清单是**双向**的：

- 清单里**没有**、这次跑出来的 → 新发现，让 CI 红，等着人去判断；
- 清单里**有**、这次一次都没出现的 → 也让 CI 红。用默认 seed 时请求是固定的，
  "没出现"就意味着容器的行为变了，那条登记已经过期；
- 清单里标的类型（差异 / 异常）和这次实际的对不上 → 还是让 CI 红。

所以清单不会悄悄过期：容器升级了、行为改了，CI 会先喊出来。

登记只是第一步。**每条差异都要再变成一条固定断言**：
`DifferentialFindingE2ETest` 里有一条能原样复现的固定请求，
期望值写在 `behavior-matrix.yaml` 里（也就是上面那张行为矩阵表），
README 那张表跟着一起长。差分测试是**探针**，
找到的东西由固定断言**接手**，变成常规回归保护。

**报告落在 `e2e/target/fuzz-diffs/`（不进版本库）**：
`report.md` 是给人看的（每条差异的第一个样例：完整请求 + base64 + 三个容器的反应），
`observations.tsv` 是给机器看的（每条被标记的观测一行）。

跑法：

```bash
# 默认：seed 20241220，5000 轮
mvn -pl e2e verify -Dtest=DifferentialE2ETest

# 换一批请求（seed 变了：这批请求不一定撞得上清单里的每一条，
# 所以换 seed 的时候只查"有没有新的差异"，不查"清单里的有没有都出现"）
mvn -pl e2e verify -Dtest=DifferentialE2ETest -Dfuzz.seed=12345 -Dfuzz.rounds=2000

# 临时跳过（比如本地只想跑别的）
mvn -pl e2e verify -Dtest=DifferentialE2ETest -Dfuzz.skip=true
```

这个测试**不受 `-De2e.container` 影响**：差分的前提是三个容器同时在场，
所以 CI 里按容器拆的三个 job 都会各跑一遍完整的差分。

---

### 12. 并发与背压

并发是这批测量面里**最容易在 CI 上变成随机红**的一块 —— 机器快一点慢一点，
同一个场景的结果就可能不一样。所以这块的做法是：**先把"怎么算通过"定死，再写断言**。

#### 怎么算通过

| 规矩 | 为什么 |
|---|---|
| 只断言显式配出来的上限 | 三个容器的默认值本来就不一样，测默认值等于测实现细节。能用配置表达的，都用启动参数配好再测 |
| 不断言毫秒数 | 只断言"每个请求拿到了什么结果"。所有等待都有上限，超时算失败，不重试 |
| 同步靠事件，不靠 sleep | 并发靠客户端的栅栏对齐；"请求已经进到控制器"靠容器日志里的一行；"连接被关掉了"靠读到 EOF |
| 不断言处理顺序 | 只统计每个请求的结果，不比谁先谁后 |
| 拒绝了几个不写死 | 队列满时到底拒了几个取决于机器快慢，只断言"至少拒了一个，而且被拒的连接一个字节都没收到" |

落到具体断言上：

| 场景 | 断言的是什么 | 为什么这么判 |
|---|---|---|
| 32 个并发请求 | 状态码都是 200，响应体逐字节相同 | 并发下串了数据就是 bug |
| 同一条连接上连续发请求 | 数这条连接上一共被服务端处理了几个请求 | 数个数，不看时间 |
| 线程池打满、队列上限 1 | 至少有一个请求一个字节都没收到 | 被拒了几个与机器快慢有关，不写死 |
| 连接数上限 2 | 数容器日志里的时间戳，最多同时进到控制器几个 | 不赌"第 3 个请求等了多久" |
| 半个请求头挂着 | 其它 8 个请求都是 200 | 有上限的等待，不比毫秒 |
| 优雅停机时 20 条在途 | 20 条都是 200，进程 30 秒内退出 | 先等日志里出现 20 行，再发 SIGTERM |

**"同时进到控制器几个"是怎么数的**：容器每处理一个慢请求都会打一行日志
（`slow probe: sleeping 3000ms`），行首是 ISO-8601 时间戳。
把这串时间戳按窗口扫一遍，取窗口内最多的条数 —— 就是同时进到控制器的最大并发数。
这样量出来的**不是**"第 3 个请求等了 3 秒"，而是一个纯计数，机器快慢都不影响结论。

#### 实测结果

**1. 同一条连接上，Tomcat 处理满 200 个请求就主动断开。**
`server.tomcat.max-keep-alive-requests`（Boot 默认 100，本仓库的 tomcat 模块在
`tomcat/src/main/resources/application.yml` 里配成了 **200**）：
第 200 个响应带上 `Connection: close`，服务端跟着把连接关掉，
客户端再发第 201 个请求就一个字节都收不到（EOF）。
Jetty 和 Undertow 没有对应的开关，同一条连接上连发 300 个请求都还活着。

> 这里量的是**本仓库的配置**，不是 Boot 的默认值 —— 三个容器模块各自带了一份
> `application.yml`，这张表里的"默认值"一律指"仓库里那份配置"。

**2. 队列满了以后，Tomcat 和 Jetty 都是掐连接，不是回 503。**
把线程池配成 8 个线程、队列上限配成 1，再打 12 个并发的慢请求：

| | tomcat | jetty | undertow |
|---|---|---|---|
| 多出来的请求 | 连接被掐断 | 连接被掐断 | 排队等着，全部成功 |
| 客户端看到什么 | EOF，一个字节都没有 | EOF，一个字节都没有 | 200 |

Tomcat 那边是执行器队列满了抛 `RejectedExecutionException: Queue capacity is full`，
连接直接被关掉；Jetty 是 `QueuedThreadPool` 拒绝执行，同样把连接掐了。
**两家都没有 503、429 这种"体面"的拒绝方式** —— 客户端只能看到"连接断了"。
Undertow 在 Boot 里压根没有队列上限这个开关
（`server.undertow.threads.worker` 只能定线程数），队列是无界的，多出来的请求只会排队。

Jetty 的属性名有个坑：队列上限是 `server.jetty.threads.max-queue-capacity`，
少写一层 `threads.` 的话配了没人读，队列还是无界的 —— 这个坑是测试先红了才发现的。

**3. 连接数上限：Tomcat 和 Jetty 限得住，Undertow 限不住。**
`server.tomcat.max-connections=2` / `server.jetty.max-connections=2` 之后，
超出来的连接不会立刻被服务，而是排队等前面腾出位置：

| | tomcat | jetty | undertow |
|---|---|---|---|
| 连接数上限配成 2 时，最多同时处理几个请求 | 2 | 2 | 3（压根没上限） |
| 留一条空闲的 keep-alive 连接时 | 1 | 1 | 2 |

Tomcat 的机制在 acceptor 上：**accept 之前先占一个连接名额**
（`AbstractEndpoint.countUpOrAwaitConnection()` → `LimitLatch`），名额满了 acceptor 就停在那儿等，
所以超出来的连接是"排在门口"而不是"连上再排队"。
Jetty 走的是 `NetworkConnectionLimit`：名额满了就调 `AbstractConnector.setAccepting(false)`，
连接器直接停止 accept，有连接断了再放行。

**"空闲的 keep-alive 连接也占名额"这条是踩出来的坑。**
e2e 夹具原来用 HttpClient 做就绪探测，探测完连接留在连接池里，
Tomcat 就凭空少一个名额，测出来的并发数从 2 掉到 1 ——
第一次跑这个场景时，差点把它当成"Tomcat 的连接上限只算 1"。
夹具改成裸 socket + `Connection: close`（探完就关）之后才测得准，
这条本身也变成了一条断言（多测一个"留着空闲连接"的场景）。

**4. 半个请求头挂着，不影响别人。**
一个连接只发了请求头的一半就停在那儿，另外 8 个请求照样都是 200 —— 三家一致。
半截请求头只占着它自己那条连接。

**5. 优雅停机时，20 条在途请求三家都等得起。**
`server.shutdown=graceful`（默认）时，20 条并发的慢请求全部拿到 200，进程再退出。
这条比 `ShutdownE2ETest` 里单条在途请求的用例压得更实：一家要是只等一条，
剩下 19 条就会当场失败。

**顺带一个没进断言表的观察**：Jetty 12 的线程池要分一部分线程给连接器
（acceptor / selector），所以 `threads.max=8` 实际处理请求的线程更少（这台机器上实测 5 个）。
具体分几个跟机器的核数有关，会飘，所以这一条只写在这儿，**没有进矩阵**。

---

## 手工验证脚本

`scripts/` 下的脚本是实验的原始记录方式，和 `e2e` 模块测的是同一批行为。

| 脚本 | 用途 |
|---|---|
| `test-gzip.sh` | 依次探测三个容器的压缩阈值（2047/2048/2049） |
| `test.sh` | 超长请求头、multipart 大小限制 |
| `test-part.sh` | multipart 文本 part + 文件 part，手工拼 boundary，含 base64 / binary 两种 `Content-Transfer-Encoding` |
| `test-part-json.sh` | multipart 的 json part + 文件 part |
| `test-user.sh` | `@ModelAttribute` 与 `@RequestBody` 两种绑定，中文编码 |
| `test-nginx.sh` | 启动三个 Nginx（24581/24582/24583）反向代理到后端，验证 `proxy_hide_header` / `proxy_pass_header` / upstream keepalive |
| `install-mitmproxy.sh` | 安装 mitmproxy，用于抓包对比三种容器的协议交互 |
| `html/` | 配套的测试页面（jQuery），可用浏览器手工验证 |

Nginx 侧通过 `host.docker.internal` 访问宿主机上的容器，端口对应关系为 `2458x → 1458x`。

---

## 端到端测试

`e2e` 模块不 mock 任何东西：它直接 `java -jar` 启动三个容器模块打包出来的**可执行 jar**，
分配随机端口、轮询 `/get` 等待就绪，然后用真实的 HTTP 请求做断言，跑完再关掉进程。
每个容器跑在独立的临时工作目录里，`uploads/` 也落在那里，不会污染仓库。

覆盖的内容：

- 基础接口与 JSON 序列化
- gzip 压缩阈值（按容器区分断言）
- 请求头超限状态码（按容器区分断言）
- 压缩响应的 mime-types、ETag / 304、错误响应体格式
- 畸形请求（缺 Host、非法请求行、非法头名）与 URL 规范化
- 原始协议：chunked、CL + TE 冲突、`Expect: 100-continue`、h2c 协商、慢速请求超时
- multipart 边界：boundary 引号、内容含分隔符、空 part、part 顺序、`filename*=`、
  重复 `Content-Disposition`、缺 `Content-Type`、`Content-Encoding: gzip`
- 优雅停机与立即停机对在途请求的影响
- 并发与背压：并发请求、keep-alive 请求数上限、队列打满、连接数上限、半个请求头挂着
- 客户端 × 容器矩阵（HttpClient 5 与 OkHttp）
- `server.*` 配置属性支持矩阵（生效 / 无效 / 起不来）
- `@ModelAttribute` / `@RequestBody` 绑定与中文编码
- 转发头处理（`X-Remote-Addr` / `X-Scheme`）
- 文件上传、列表、下载、删除全链路
- multipart part 齐全 / 缺失两种情况
- multipart 异常场景：超出大小限制（413）、上传传到一半断开（400）
- `Content-Transfer-Encoding: base64` 与 part 头长度的容器差异（按容器区分断言）
- **路径穿越防护**（见下）
- **差分测试**：固定 seed 随机造畸形请求，同一份字节打三个容器，比对状态码

测试类按主题拆开，每个类一个 `@ParameterizedTest`，一个容器只起一次进程：

| 测试类 | 覆盖 |
|---|---|
| `ContainerE2ETest` | 基础接口、JSON、模型绑定、转发头、文件 CRUD |
| `ResponseBehaviorE2ETest` | 压缩 mime-types、304/ETag、错误响应体格式 |
| `MalformedRequestE2ETest` | 畸形请求与 URL 规范化 |
| `ProtocolE2ETest` | 原始协议与 h2c 协商 |
| `MultipartEdgeCaseE2ETest` | multipart 边界场景 |
| `ShutdownE2ETest` | 优雅停机 |
| `ConcurrencyE2ETest` | 并发与背压 |
| `ClientMatrixE2ETest` | 客户端 × 容器矩阵 |
| `PropertyProbeE2ETest` | `server.*` 配置属性支持矩阵 |
| `DifferentialE2ETest` | 差分测试：随机畸形请求打三个容器，找没登记过的差异 |
| `DifferentialFindingE2ETest` | 差分测试发现的差异，固化成固定断言 |

**结论和断言共用一份数据**：`e2e/src/test/resources/behavior-matrix.yaml` 和
`e2e/src/test/resources/property-matrix.yaml` 是唯一来源，
README 里那两张表由它们渲染，断言也从它们取值，改了矩阵忘了同步文档会让 CI 直接红。

差分测试另有一份 `e2e/src/test/resources/fuzz-known-differences.yaml` ——
差分跑出来的每一条差异都得登记在那儿，没登记的、或者登记的类型和这次对不上的，都让 CI 红。

配置属性矩阵的量法是"带着这条配置起一次容器，再发一个能暴露差异的请求" ——
一组配置共用一次启动（起一次容器要 3 秒多，一个属性起一次太慢），
所以同组属性之间不能互相干扰。表里每个"生效 / 无效 / 起不来"都是实测出来的。

CI 配置在 `.github/workflows/e2e.yml`：按容器拆成三个 matrix job 跑，另有一个 JDK 17 / 21 / 25 的构建矩阵。

Maven 依赖下载做了三层保护 —— GitHub runner 的出口 IP 是共享的，job 冷启动时很容易被 Maven Central 限流（429）：

1. `.github/maven-settings.xml` 把 Google 托管的 Maven Central 全量镜像插到仓库列表**最前面**当首选源，官方源留在最后兜底；
2. 构建矩阵串行执行（`max-parallel: 1`），后一个 job 直接命中前一个写好的 Maven 缓存，避免多个 job 同时冷启动去打仓库；
3. 每条 mvn 命令带 wagon 重试，外加三次重跑兜底。

---

## 安全修复记录

2026-12 的加固，修复前的问题都可以被实际触发：

| 问题 | 位置 | 修复 |
|---|---|---|
| **路径穿越**：`getOriginalFilename()` 未净化，`filename=../x.txt` 能把文件写到 `uploads/` 之外 | `FilesController`、`FilesStorageServiceImpl` | 新增 `SafeFileName` 统一校验文件名，存储层再做一次 `normalize() + startsWith(root)` 兜底，非法文件名返回 400 |
| **NPE → 500**：`@RequestPart(required=false)` 拿到 null 后直接 `isEmpty()` | `FilesController` | 判空后返回 400 |
| **NPE → 500**：`requestDTO.getData()` 为 null | `BasicService` | Controller 层校验，抛 `ResponseStatusException(400)` |
| **错误语义错位**：文件不存在返回 500 | `FilesStorageServiceImpl` | 新增 `StoredFileNotFoundException`，返回 404 |
| **客户端错误报成 500**：上传被截断（undertow）、part 头超限（tomcat） | Spring 的 `DefaultHandlerExceptionResolver` 不处理 `MultipartException` | 新增 `MultipartExceptionAdvice`，统一收敛成 400 / 413 |
| **无效配置**：注册了 reactive 栈的 `ForwardedHeaderTransformer`，在 Servlet 应用中完全不会生效 | `UndertowConfig` | 换成 Servlet 栈的 `ForwardedHeaderFilter`，并下沉到 `common` 让三个容器行为一致 |

`FilesController` 的 `load` / `delete` 也走了同一套路径解析，非法路径同样返回 400。

---

## 技术栈

- Spring Boot 3.4.13（Spring Framework 6.2.15）
- JDK 17 编译，CI 同时验证 JDK 17 / 21 / 25
- commons-lang3 3.22.0
- 客户端样例：Apache HttpClient 5.7、OkHttp 4.12.0
- 测试：JUnit 5 + JDK 自带 `HttpClient`（无额外测试依赖）
