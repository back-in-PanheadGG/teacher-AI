# MODULE 05｜区块 5：代码互动与受限运行沙箱（Code Sandbox）

> **认领状态**：开放选岗
> **标签**：调试协议设计 + 隔离执行沙箱 + 安全熔断

| 项目 | 说明 |
| --- | --- |
| 所属代码模块 | `block5-code-sandbox` |
| 推荐适配同学 | 对操作系统/进程隔离、Docker 沙箱、安全防护或调试器原理感兴趣的同学 |
| 数据表前缀 | `sandbox_`（调试会话审计表 + 内存活跃会话管理器） |
| 核心技术栈 | Spring Boot、SSE、ProcessBuilder / Docker、Python `bdb` 调试包装器 |
| 依赖外部模块 | 仅只读依赖区块 4 的 `LessonCodeQueryService`（获取代码示例） |
| 难度与工作量 | 技术难度 ★★★★☆ \| 独立度 ★★★★★ \| 天然独立支线，极易做出亮眼演示 |

---

## 一、模块定位与业务边界

区块 5 是整套架构中最具技术差异化的亮点支线，专门服务于编程类课程（如 Python、算法、数据结构）的课堂互动演示。它遵循架构设计中“协议稳定、内核可演进”的原则：对外向前端提供一套统一的断点/单步/变量观测协议，对内通过运行时适配层按需拉起受限隔离环境执行代码，既能让教师在课堂上实时演示变量变化，又通过超时熔断和权限隔离彻底杜绝恶意代码拖垮后端服务器。

### 边界防扯皮清单（明确做什么 & 不做什么）

- **【本模块必须做】**
  1. 互动网关与调试会话生命周期管理（创建、心跳、超时自动回收、主动销毁）；
  2. 统一调试控制协议（设置断点、开始运行、单步执行、继续、停止）与统一事件推送协议（暂停行号、可见局部变量表、控制台输出、完成/超时状态）；
  3. 分阶运行时内核：第一阶必达“协议完备的受控模拟/轻量步进内核”，第二阶实现“真实受限隔离执行环境（推荐 Python `bdb` 沙箱子进程或无网 Docker 容器）”。
- **【本模块绝对不做】**
  - 不修改或保存课时版本内容（只读拉取区块 4 的代码）；
  - 不调用任何大模型接口（不依赖区块 1 的 AI 适配）；
  - 不做前端复杂 IDE 编辑器（组长前端只提供基础行号断点勾选和变量展示区）。

---

## 二、详细功能实现清单

### 2.1 互动网关与调试会话生命周期管理

- **会话初始化与能力探测**：接收前端传入的 `versionId` 与 `codeBlockId`，调用区块 4 的 `LessonCodeQueryService.getCodeBlock()` 拉取源码与语言类型，创建唯一 `debugSessionId`，并返回当前语言运行时支持的能力清单（如 `["BREAKPOINT", "STEP_OVER", "INSPECT_LOCALS", "TIMEOUT_GUARD"]`）。
- **活跃会话控制与定时回收**：在内存中维护活跃会话表（限制全局最大并发沙箱会话数，如 ≤ 10 个，超限返回 429）。后台定时任务每 30 秒扫描一次闲置超过 3 分钟或超时的会话，强制终止底层进程并释放所有资源。

### 2.2 统一调试协议与运行时适配层（核心解耦设计）

- **RuntimeAdapter 策略抽象**：定义统一调试内核接口，彻底解耦上层网关与底层执行方式。允许通过配置文件一键切换 `MockStepRuntime`（零环境依赖保底演示）与 `PythonSandboxRuntime`（真实隔离调试）。
- **统一事件模型推送**：无论底层采用何种执行内核，均通过 SSE 向前端推送统一格式的 `DebugEventDTO`：事件类型（`PAUSED` / `OUTPUT` / `COMPLETED` / `TIMEOUT` / `ERROR`）、当前暂停行号 `currentLine`、可见局部变量快照 `Map<String, String> locals`、标准输出增量 `stdoutDelta`、会话状态 `status`。

### 2.3 受限隔离执行环境与安全熔断（推荐优先攻克 Python 3）

- **真实断点与变量采集（Python 方案最易落地）**：编写一个约 80 行的受控 Python 调试包装脚本（基于标准库 `bdb.Bdb`），通过标准输入接收 JSON 指令（`set_bp` / `run` / `step` / `continue` / `stop`），在命中用户断点或单步暂停时，拦截当前栈帧的 `f_lineno` 与安全的 `f_locals` 浅层字符串快照，以单行 JSON 输出到 stdout 供 Java 网关读取并推送给前端。
- **多层安全隔离与资源熔断**：
  1. 静态黑名单预检：拒绝包含 `import os`、`subprocess`、`socket`、`open`、`__import__`、`eval` 等高危关键字的代码；
  2. 进程级硬超时：单次运行步骤设置严格超时（如 5 秒），超期立即调用 `process.destroyForcibly()` 并推送 `TIMEOUT` 事件；
  3. 进阶容器隔离（加分项）：使用 Docker 启动无网络（`--network=none`）、只读文件系统（`--read-only`）、限核限内存（`--cpus=0.5 --memory=128m`）的一次性容器执行代码。

---

## 三、核心技术要求与安全指标

| 要求类别 | 具体技术指标与实现规范 |
| --- | --- |
| 协议稳定性（红线） | 前端只对接 REST 控制指令 + SSE 事件流，严禁因底层从 Mock 切换到真实 Python/Docker 沙箱而改动任何 REST 路径或事件 JSON 字段。 |
| 防死循环与防炸机 | 死循环代码（如 `while True: pass`）必须在 5 秒内自动熔断；单次输出截断上限 ≤ 16KB（防止 print 刷屏打爆内存）；全局并发会话数强制设限。 |
| 零僵尸进程残留 | 无论是正常结束、超时中断还是前端主动调用 `DELETE` 结束会话，必须确保底层 OS 子进程或容器 100% 销毁（配合 `try-finally` 与 JVM `ShutdownHook` 兜底）。 |
| 支持语言范围 | 课堂阶段聚焦做好 1 门主流教学语言（强烈推荐 Python 3，最易用标准库 `bdb` 实现行级断点与变量观测）；其他语言通过能力探测优雅降级为“只读代码展示”或 Mock 步进。 |

---

## 四、数据存储设计（表前缀：`sandbox_`）

| 表名 | 核心字段 | 字段类型与约束 | 业务说明 |
| --- | --- | --- | --- |
| `sandbox_session` | `session_id`, `version_id`, `block_id`, `language`, `runtime_mode`, `status`, `exit_reason`, `created_at`, `closed_at` | `VARCHAR(36) PK`, `VARCHAR(32)`, `VARCHAR(16)`, `VARCHAR(16)`, `VARCHAR(128)` | 代码互动会话审计记录表（活跃进程句柄与管道流仅存内存 `ConcurrentHashMap`，落表用于状态追踪与超时排查） |

---

## 五、接口契约规范

### 5.1 REST / SSE 接口清单（给前端代码区调用）

| Method | REST / SSE 路径 | 核心入参 | 响应数据 / 事件 | 关键错误码 |
| --- | --- | --- | --- | --- |
| `POST` | `/api/code-sessions` | `versionId`, `codeBlockId`（或开发期支持传 `customCode`） | `{ sessionId, language, sourceCode, capabilities[] }` | `40406` 代码块不存在 / `42901` 沙箱满载 |
| `GET` | `/api/code-sessions/{sessionId}/events` | Path: `sessionId` | `text/event-stream`（`PAUSED` / `OUTPUT` / `COMPLETED` / `TIMEOUT` / `ERROR`） | `40408` 会话不存在 |
| `POST` | `/api/code-sessions/{sessionId}/commands` | `command(SET_BREAKPOINT/RUN/STEP/CONTINUE/STOP)`, `breakpoints[]` | `{ accepted: true, sessionStatus }` | `40006` 非法状态指令 / `40301` 触发安全黑名单 |
| `DELETE` | `/api/code-sessions/{sessionId}` | Path: `sessionId` | `{ closed: true, recycled: true }` | `40408` 会话不存在 |

### 5.2 统一调试指令与暂停事件契约（纳入 `common-contract`）

```java
public record DebugCommandRequest(
    DebugCommandType command,   // SET_BREAKPOINT, RUN, STEP, CONTINUE, STOP
    List<Integer> breakpoints   // 1-based 行号列表（仅 SET_BREAKPOINT 时必填）
) {}

public record DebugEventDTO(
    String sessionId,
    DebugEventType eventType,   // PAUSED, OUTPUT, COMPLETED, TIMEOUT, ERROR
    Integer currentLine,        // 当前暂停的行号（未暂停时可为 null）
    Map<String, String> locals, // 当前栈帧可见局部变量键值对（值长度截断 ≤ 200 字符）
    String stdoutDelta,         // 本步新增标准输出
    String message              // 提示或超时/错误原因
) {}
```

### 5.3 依赖的外部接口

- **区块 4 · `LessonCodeQueryService`**：仅在初始化会话时只读调用 `getCodeBlock(versionId, blockId)` 拉取源码。开发期直接接入区块 4 的 Mock 实现或通过测试开关传入本地样例代码即可独立跑通全部测试。

---

## 六、独立自测策略与分阶段验收标准

| 阶段 | 核心交付物 | 可量化验收标准（含必测用例） |
| --- | --- | --- |
| **M1（第 1 周前半）** | 协议定义 + 会话网关 + `MockStepRuntime` 保底内核 | 跑通全协议闭环：创建会话 → 设置第 3 行断点 → RUN 在第 3 行推送 `PAUSED` 与变量 → STEP 推至第 4 行 → STOP 结束并清理会话。 |
| **M2（第 2 周）** | Python `bdb` 受限执行内核 + 安全熔断单测 | 必测 3 类极端用例：① 正常求和循环代码，精准在断点处暂停并回传真实累加变量 `i` 和 `total`；② 恶意死循环代码 `while True: pass`，5 秒内精准推送 `TIMEOUT` 且任务管理器无残留 python 进程；③ 含 `import os` 的越权代码，提交即被安全预检拦截返回 `40301`。 |
| **M3（第 3 周）** | 与区块 4 及组长前端联调演示 | 在前端 Tab 4 选中区块 4 真实课时生成的排序/算法代码示例，现场点击行号设断点并演示单步执行观察变量实时跳动。 |

---

## 七、团队协作红线

1. **代码模块物理隔离**：所有人只能在自己负责的 Maven 子模块目录下开发。跨模块调用严禁直接 `import` 他人的 `Impl`、`Controller` 或 `Mapper`，必须只通过公共契约模块 `common-contract` 中定义的 Java Interface 和 DTO 通信。
2. **数据库表前缀隔离**：每个区块独立建表、独立读写，严禁跨模块执行 SQL JOIN 查询他人表。若需他人数据，必须调用对方暴露的 Java 契约接口。
3. **契约优先与 Mock 并行**：第 1 阶段（前 2~3 天）全员共同定稿 `common-contract` 接口，且每个接口提供方必须交付一个 Mock 假实现。开发期通过开关本地跑通自己的真实逻辑 + 别人的 Mock 逻辑，零阻塞并行。
4. **Git 分支与 PR 纪律**：每人从 `main` 拉取独立特性分支（`feat/block1` ~ `feat/block5`）。任何对 `common-contract` 的修改必须提交 Pull Request，并由组长及至少 1 名调用方成员 Review 通过后方可合入。
