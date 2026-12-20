# spring-boot-showcase

[![E2E](https://github.com/dyrnq/spring-boot-showcase/actions/workflows/e2e.yml/badge.svg)](https://github.com/dyrnq/spring-boot-showcase/actions/workflows/e2e.yml)

一套跑在 **Spring Boot 3.4.13** 上的容器行为对照实验。

同一份业务代码分别挂在 **Tomcat / Jetty / Undertow** 三种嵌入式容器上启动，配合 Nginx 反向代理与 mitmproxy 抓包，
用来观察三种容器在协议细节上的真实差异：压缩阈值、keep-alive 行为、请求头上限、multipart 解析、转发头处理，
以及用**差分测试**（同一份随机畸形请求打三个容器，比对状态码）撞出来的那些边角。

结论分两层：README 里是**总表和索引**，每一项的展开在 [`docs/`](docs/) 里；
表和断言共用同一份 YAML，改了容器行为会让 CI 直接红。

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
├── docs/            # 实测结论的展开（README 里只有总表和索引）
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

下面这些差异已经按主题拆进 [`docs/`](docs/)，这里是索引和两张总表。

### 结论索引

| 节 | 主题 | 结论摘要 | 展开 |
|---|---|---|---|
| 1 | gzip 压缩阈值 | tomcat / jetty 是 `>= 2048` 才压，undertow 是 `> 2048` | [protocol.md](docs/protocol.md) |
| 2 | 请求头超限时的状态码 | jetty 回 431，另外两个回 400 | [protocol.md](docs/protocol.md) |
| 3 | 其他（Server 头 / keep-alive） | 三个容器各带各的配置 | [protocol.md](docs/protocol.md) |
| 4 | 转发头（X-Forwarded-\*） | 三家统一走 `ForwardedHeaderFilter` | [protocol.md](docs/protocol.md) |
| 5 | 原始协议 | CL + TE 冲突只有 tomcat 收下；h2c 只有 undertow 不认 preface | [protocol.md](docs/protocol.md) |
| 6 | multipart 解析 | base64 的 part 只有 undertow 会解码；part 头上限只有 tomcat 有 | [multipart.md](docs/multipart.md) |
| 7 | multipart 边界场景 | 13 种怪写法里只有"重复 `Content-Disposition`"三家不同 | [multipart.md](docs/multipart.md) |
| 8 | 优雅停机 | `graceful` 跑完在途请求，`immediate` 直接掐断 | [runtime.md](docs/runtime.md) |
| 9 | 客户端 × 容器矩阵 | 换客户端不改变结果，报文层面有差别 | [runtime.md](docs/runtime.md) |
| 10 | 配置属性支持矩阵 | `server.*` 里"元数据有 ≠ 能用"的那一批 | [properties.md](docs/properties.md) |
| 11 | 并发与背压 | 队列满了是掐连接不是 503；空闲 keep-alive 也占连接名额 | [concurrency.md](docs/concurrency.md) |
| 12 | 差分测试 | 5000 轮随机畸形请求撞出 17 种差异 | [differential.md](docs/differential.md) |

### 配置属性支持矩阵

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

每条属性怎么量的、七条值得记的结论，见 [docs/properties.md](docs/properties.md)。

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
