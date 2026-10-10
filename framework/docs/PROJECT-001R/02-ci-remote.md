# PROJECT-001R / 02 — CI runner 远端化：`github.com` 可达性的重新评估

> 001Q 记录「`github.com` 实测可达（HTTP 200）」，并据此提出
> 「runner 下载阻塞需重新评估」。本阶段**重新实测**，结论与 001Q **相反**。
> 本文件同时**更正** 001Q 的记录。

## 0. 结论先行

**CI runner 远端化在本环境不可执行。** 三条独立证据，全部指向同一原因：
`github.com` 本体不可达，而 `actions/runner` 二进制与所有 git 传输
都只经由 `github.com`。

| 判据 | 结果 |
|---|---|
| `curl https://github.com` | **0/5 可达**（5 次全部超时，无 HTTP 码） |
| `git clone https://github.com/octocat/Hello-World.git` | **失败** |
| `curl -L .../actions/runner/releases/download/...tar.gz` | **超时/失败** |
| 对照：`curl https://api.github.com` | **3/3 = 200** |

---

## 1. 逐项实测证据

### 1.1 `github.com` 连测 5 次

```console
$ for i in 1 2 3 4 5; do curl -sS -o /dev/null \
    -w "%{http_code} connect=%{time_connect}s total=%{time_total}s" \
    https://github.com; done
  第 1 次:            ← 无输出（超时）
  第 2 次:            ← 无输出（超时）
  第 3 次:            ← 无输出（超时）
  第 4 次:            ← 无输出（超时）
  第 5 次:            ← 无输出（超时）
```

### 1.2 对照组 `api.github.com` 连测 3 次

```console
  第 1 次: 200 connect=3.367736s
  第 2 次: 200 connect=0.112617s
  第 3 次: 200 connect=0.102790s
```

**对照组稳定 200，主组 0/5** —— 这排除了「整体断网」，
也排除了「DNS 失败」。DNS 两条都正常解析：

```console
$ getent hosts github.com api.github.com objects.githubusercontent.com
20.205.243.166      github.com
20.205.221.168      api.github.com
185.199.110.133     objects.githubusercontent.com
185.199.111.133     objects.githubusercontent.com
```

### 1.3 `git clone` 实测

```console
$ git clone --depth 1 https://github.com/octocat/Hello-World.git
fatal: unable to access 'https://github.com/octocat/Hello-World.git/':
Failed to connect to github.com port 443 after 133416 ms:
Could not connect to server
```

### 1.4 `actions/runner` 二进制下载实测

```console
$ curl -sSL -o /dev/null -w "%{http_code}" \
    https://github.com/actions/runner/releases/download/v2.311.0/\
actions-runner-linux-x64-2.311.0.tar.gz
超时/失败
```

release 资产 302 跳转到 `objects.githubusercontent.com`，
而跳转请求发往 `github.com` —— 卡在第一跳。

### 1.5 失败发生在哪一层：TLS/SNI

这一层诊断值得记录，因为它**不是**简单的 TCP 封锁：

```console
$ bash -c 'cat < /dev/null > /dev/tcp/github.com/443'
通                       ← TCP 三次握手能完成

$ curl -v https://github.com/
*   Trying 20.205.243.166:443...
                            ← 之后无任何进展，45s 超时

$ openssl s_client -connect github.com:443 -servername github.com -brief
                        ← 无输出，握手不完成
```

**TCP 通、TLS 不通** —— 这是典型的 SNI/TLS 层阻断特征。
`/dev/tcp` 的「通」不可信：它只证明 SYN 有应答，
后续握手会被静默丢弃。

---

## 2. 对 001Q 记录的更正

| 阶段 | 记录 | 实际情况 |
|---|---|---|
| PROJECT-001K / 001N | `github.com` 不可达 | ✅ 与本阶段一致 |
| **PROJECT-001Q** | 「`github.com` 实测可达（HTTP 200）」 | ❌ **未能复现** |
| PROJECT-001R（本阶段） | `github.com` 0/5；`api.github.com` 3/3=200 | 回到 001K/N 的结论 |

**更正表述**：001Q 的那次 200 应视为**瞬时观测**，不足以支撑
「阻塞已解除」的判断。本阶段 0/5 的结果**不支持**该判断成立。

> 这本身就是一条纪律：**单次连通性观测不构成状态变更**。
> 001Q 基于一次 200 就重估阻塞，是过早结论。本阶段以 5 次连测 + 对照组 +
> clone + 下载共四类独立证据，才得出结论。

---

## 3. 即便可达，仍无法完成 —— 第二重阻断

需要说清楚：`github.com` 不可达**不是唯一**的障碍。
即使网络恢复，以下三条仍然成立：

1. **无远端仓库凭据**。本工作区没有配置任何 remote，
   也没有 GitHub token。创建远端仓库需要用户授权的凭据。
   ```console
   $ git remote -v
   （无输出）
   ```
2. **runner 注册需要 API 下发的注册令牌**，
   且需以仓库级权限获取 —— 同样需要凭据。
3. **`actions/runner` 需要与 GitHub Actions 控制面持续长连接**。
   本环境对 `github.com` 443 只有 TCP、无 TLS，
   长连接无法建立。

因此 **B2/B3 的实际状态是：未执行（前置条件不成立）**，
不是「尝试后失败」。我没有创建 runner、没有 push、没有触发 workflow。

---

## 4. 诚实性声明

- 本阶段**没有**注册任何 runner。
- 本阶段**没有** push 到任何远端。
- 本阶段**没有**在远端跑过任何 workflow。
- 本阶段**没有**触发或观察到任何 CI 运行。

**不得**据本文件声称「CI 已远端化」或「runner 注册成功」。
本文件记录的是：**重新评估完成，结论为不可执行，阻断点已精确定位。**

---

## 5. 解除条件

CI 远端化需要**同时**满足：

| # | 条件 | 当前状态 |
|---|---|---|
| 1 | `github.com` TLS 可达（持续，非瞬时） | ❌ 0/5 |
| 2 | 提供 GitHub 凭据（token 或 SSH key） | ❌ 未配置 |
| 3 | 远端仓库存在（或授权创建） | ❌ 无 remote |
| 4 | 能持续连通 Actions 控制面 | ❌ 依赖条件 1 |

**条件 1 与 2 都必须由外部提供**，本阶段无法自行解除。
已登记为阻塞项 `B-CI-REMOTE`，见 `07-risk-and-gates.md`。