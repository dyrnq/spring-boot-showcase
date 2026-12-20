# multipart 解析与边界场景

> 这是 [README](../README.md) 里"实测结论"的展开部分。表和断言的单一来源仍然是
> `e2e/src/test/resources/behavior-matrix.yaml`，改动容器行为会让 CI 失败。

## 6. multipart 解析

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

## 7. multipart 边界场景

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
