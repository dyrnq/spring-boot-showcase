# 差分测试：同一份畸形请求打三个容器

> 这是 [README](../README.md) 里"实测结论"的展开部分。

## 12. 差分测试：同一份畸形请求打三个容器

前面 11 节都是"**先想好一个场景，再去测**" —— 能覆盖的是已经想到的差异。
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
期望值写在 `behavior-matrix.yaml` 里（也就是 README 那张行为矩阵表），
那张表跟着一起长。差分测试是**探针**，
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
