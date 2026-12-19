# spring-boot-showcase

[![E2E](https://github.com/dyrnq/spring-boot-showcase/actions/workflows/e2e.yml/badge.svg)](https://github.com/dyrnq/spring-boot-showcase/actions/workflows/e2e.yml)

一套跑在 **Spring Boot 3.4.13** 上的容器行为对照实验。

同一份业务代码分别挂在 **Tomcat / Jetty / Undertow** 三种嵌入式容器上启动，配合 Nginx 反向代理与 mitmproxy 抓包，
用来观察三种容器在协议细节上的真实差异：压缩阈值、keep-alive 行为、请求头上限、multipart 解析、转发头处理等。

> 这是一个**实验床**，不是业务应用。所有代码都写在能跑通的前提下，没有做过生产级加固。

---

## 模块结构

| 模块 | 角色 | 产物 | 默认端口 |
|---|---|---|---|
| `spring-boot-showcase-parent` | 父 POM，Boot 3.4.13 / JDK 17 / hutool 5.8.48 | pom | — |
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

# 跑端到端测试（会真实启动三个容器，约 15 秒）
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

### 6. 客户端 × 容器矩阵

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
- `@ModelAttribute` / `@RequestBody` 绑定与中文编码
- 转发头处理（`X-Remote-Addr` / `X-Scheme`）
- 文件上传、列表、下载、删除全链路
- multipart part 齐全 / 缺失两种情况
- multipart 异常场景：超出大小限制（413）、上传传到一半断开（400）
- `Content-Transfer-Encoding: base64` 与 part 头长度的容器差异（按容器区分断言）
- **路径穿越防护**（见下）

CI 配置在 `.github/workflows/e2e.yml`：按容器拆成三个 matrix job 跑，另有一个 JDK 17 / 21 的构建矩阵。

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
- JDK 17 编译，CI 同时验证 JDK 17 / 21
- hutool 5.8.48、commons-lang3 3.22.0
- 客户端样例：Apache HttpClient 5.7、OkHttp 4.12.0
- 测试：JUnit 5 + JDK 自带 `HttpClient`（无额外测试依赖）
