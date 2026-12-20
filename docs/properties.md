# 配置属性支持矩阵

> 这是 [README](../README.md) 里"实测结论"的展开部分。表和断言的单一来源仍然是
> `e2e/src/test/resources/property-matrix.yaml`，改动容器行为会让 CI 失败。

## 10. 配置属性支持矩阵

`server.*` 里的配置，**元数据里有 ≠ 真的能用**。这张表由
`e2e/src/test/resources/property-matrix.yaml` 生成，**代码里的断言也从同一份文件取值**。

结论只有三种：

| 结论 | 意思 |
|---|---|
| 生效 | 配了以后可观测的行为确实变了 |
| 无效 | 容器正常起来了，但这条配置没有改变任何行为 |
| 起不来 | 容器直接启动失败 |

表本身在 [README](../README.md#配置属性支持矩阵)，下面每条属性都是"带着这条配置起一次容器，
再发一个能暴露差异的请求"量出来的，没有一行是照着文档抄的。几条值得记的：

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
