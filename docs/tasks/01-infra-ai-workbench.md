# MODULE 01｜区块 1：基础底座、AI 适配中台与极简备课工作台

> **认领状态**：组长默认认领（组员优先从区块 2~5 中挑选）
> **标签**：基础设施 + AI 网关 + 极简 Vue 3 前端

| 项目 | 说明 |
| --- | --- |
| 所属代码模块 | `common-contract` / `block1-infra-ai` / `app-bootstrap` / `frontend` |
| 认领状态 | 组长默认负责（组员优先从区块 2~5 中挑选） |
| 数据表前缀 | `sys_`（项目、异步任务、模型调用日志） |
| 核心技术栈 | Spring Boot、SSE、RestClient/WebClient、Vue 3 + Element Plus |
| 依赖外部模块 | 零后端业务依赖（为区块 2/3/4/5 提供底层支撑） |
| 难度与工作量 | 技术难度 ★★★☆☆ \| 协调沟通 ★★★★★ \| 适合组长总控联调 |

---

## 一、模块定位与业务边界

区块 1 是整个 AI 互动备课系统的“水电煤底座”与“演示门面”。在后端侧，它承接所有外部入口（REST/SSE 与基础项目权限），统一封装外部大模型与语音转写调用，并维护全系统的异步任务进度推送中心；在前端侧，它提供一个结构清晰、无需华丽视觉包装的极简 Vue 3 工作台，确保 5 个区块的接口能被直观点击、实时看到状态流转并顺利演示。

### 边界防扯皮清单（明确做什么 & 不做什么）

- **【本模块必须做】**
  1. 搭建 Maven 多模块工程、全局统一返回体与异常处理、Swagger/OpenAPI 聚合文档；
  2. 备课项目增删改查与简易用户/项目权限校验；
  3. 统一异步任务表与 SSE 实时事件推送；
  4. 统一封装云端大模型（对话/结构化输出/向量化/多模态）与语音转写适配器，并提供一键 Mock 开关；
  5. 极简 Vue 3 前端（套 Element Plus 默认组件跑通 4 个核心操作 Tab）。
- **【本模块绝对不做】**
  - 不写 PDF/PPT 文档解析与向量检索算法（归区块 2）；
  - 不写教学多轮追问状态机与教学编排逻辑（归区块 3）；
  - 不写课时版本号校验、补丁生成与 Word/PPT 导出（归区块 4）；
  - 不写代码断点调试与沙箱进程管理（归区块 5）。

---

## 二、详细功能实现清单

### 2.1 多模块工程底座与全局契约治理

- **Maven 多模块装配**：建立父 POM，统一锁定 Spring Boot、JDK 21、持久化、Swagger（SpringDoc）等依赖版本；建立 `common-contract`、`block1~block5` 及 `app-bootstrap` 启动模块，通过 Maven 依赖关系在编译期强制禁止区块间非法跨层引用。
- **统一响应与错误码规范**：定义 `ApiResponse<T>`（`code`、`message`、`data`、`traceId`、`timestamp`）与全局 `@RestControllerAdvice` 异常拦截器。预定义跨模块统一业务错误码（如 `40901` 版本冲突、`50201` 解析失败、`50401` 模型/沙箱超时）。
- **项目与简易权限管理**：支持教师创建、查看、切换备课项目；首版采用轻量级 Token/Header 或固定教师账号上下文校验 `projectId` 归属权限，避免在登录注册上消耗过多课堂时间。

### 2.2 统一异步任务中心与 SSE 实时推送总线

- **异步任务生命周期管理**：为区块 2（资料解析）、区块 3（课时生成）、区块 4（文件导出）提供统一任务创建与状态更新接口，状态流转严格遵循 `PENDING → RUNNING → SUCCEEDED / FAILED`，并持久化进度百分比、阶段说明和结果负载 JSON。
- **SSE 事件通道管理**：按 `projectId` 维护 `SseEmitter` 连接池（使用 `ConcurrentHashMap` 保证线程安全），支持心跳保活（每 25 秒发送 ping 注释防代理断连）、客户端断连自动清理，以及断线后通过 REST 查询任务最新状态兜底。

### 2.3 云端模型 API 适配层与语音转写适配

- **多模型策略适配（Adapter 模式）**：统一封装 OpenAI 兼容协议（可无缝切换 DeepSeek、通义千问、智谱、OpenAI 等），对外彻底隐藏 API Key、BaseURL、HTTP 重试和厂商字段差异。
- **结构化输出与容错**：在 `generateStructured()` 中内置 JSON Schema 提示约束、Markdown 代码块清洗（剥离 ```` ```json ````）及反序列化失败自动重试 1 次机制，并记录 Token 消耗与耗时到 `sys_model_log`。
- **语音转写适配**：接收前端上传的音频片段（mp3/wav/webm），调用云端 ASR 接口（或 Mock 返回预设教学话术），将语音转为纯文本后交由前端填入统一对话框，进入区块 3 的对话流。
- **全局 Mock 开关**：通过配置项 `app.ai.mock=true`（兼容 `teacherai.mock.block1-ai=true`），在不消耗任何 API 费用、甚至断网环境下，直接返回合法的假对话、假意图 JSON、假向量（固定维度 `float[]`）和假课时结构，保障全组开发零阻塞。

### 2.4 极简 Vue 3 备课工作台（重流程跑通、不卷 UI 美化）

- **极简框架布局**：Vue 3 + Vite + Element Plus，顶部下拉选/新建项目，主体为 4 个标准 Tab，全部使用组件库默认样式，不写复杂动画与定制 CSS。
- **Tab 1 · 资料管理区**：`el-upload` 上传课件 + 用途输入框 + 资料状态表格；建立全局 `EventSource` 订阅 SSE，自动刷新解析进度条与就绪状态。
- **Tab 2 · 对话与备课编排区**：简易消息列表 + 文本输入框 + “上传语音转写”按钮 + 右侧只读展示当前结构化意图 JSON；当状态就绪时高亮“确认生成课时”按钮并显示生成进度。
- **Tab 3 · 课时预览、修改与导出区**：版本下拉框 + `<iframe>` 渲染区块 4 返回的 HTML 预览 + 局部修改表单（选择 `blockId` + 输入修改意见 + 提交，遇到 409 冲突弹窗提示刷新） + 一键导出 HTML/PPTX/DOCX 下载按钮。
- **Tab 4 · 代码互动调试区**：从当前课时选择代码示例 + 简易带行号代码列表（点击行号切换断点高亮） + 4 个控制按钮（运行 / 单步 / 继续 / 结束） + 右侧只读文本框实时展示 SSE 推回的当前行号、可见变量 JSON 与标准输出。

---

## 三、核心技术要求与性能指标

| 要求类别 | 具体技术指标与实现规范 |
| --- | --- |
| 后端框架与语言 | Java 17+（当前仓库统一 JDK 21），Spring Boot，Maven 多模块结构，数据库选用 MySQL 8.0 或 SQLite/H2/PostgreSQL（全组统一）。 |
| HTTP 与超时容错 | 模型调用使用 `RestClient` / `WebClient`，强制配置连接超时 ≤ 5s、读取超时 ≤ 60s，针对 429/5xx 实现指数退避重试（最多 2 次）。 |
| 并发与连接管理 | SSE 连接池支持 ≥ 50 并发连接不泄漏；接口异步化，符合大赛 A12 不少于 10 个异步 API 及并发 ≥ 10 人的基础要求。 |
| 密钥与配置安全 | 严禁将任何大模型 API Key 硬编码或提交至 Git 仓库，必须通过环境变量或本地 `application-local.yml`（加入 `.gitignore`）注入。 |
| 前端技术栈 | Vue 3（Composition API）+ Vite + Axios + Element Plus；统一封装 Axios 拦截器处理 `ApiResponse` 与 409/500 弹窗。 |

---

## 四、数据存储设计（表前缀：`sys_`）

| 表名 | 核心字段 | 字段类型与约束 | 业务说明 |
| --- | --- | --- | --- |
| `sys_project` | `id`, `name`, `subject`, `owner_id`, `created_at`, `updated_at` | `VARCHAR(36) PK`, `VARCHAR(128)`, `VARCHAR(64)` | 备课项目基础信息与归属权限记录 |
| `sys_async_task` | `task_id`, `project_id`, `task_type`, `status`, `progress`, `message`, `payload_json`, `created_at` | `VARCHAR(36) PK`, `VARCHAR(32)`, `INT(0-100)`, `TEXT` | 跨模块统一异步任务状态表（PARSE/GENERATE/EXPORT） |
| `sys_model_log` | `id`, `project_id`, `scene`, `model_name`, `latency_ms`, `prompt_tokens`, `status`, `error_msg` | `BIGINT PK`, `VARCHAR(64)`, `INT`, `VARCHAR(16)` | 大模型与语音转写调用审计与耗时监控日志 |

---

## 五、接口契约规范

### 5.1 对外暴露的 Java 内部接口（位于 `common-contract` 模块，供区块 2/3/4 调用）

```java
public interface ModelAdapterClient {
    /** 通用文本多轮对话 */
    String chat(ChatRequest req);
    /** 约束返回结构化 JSON 并自动反序列化为指定 DTO */
    <T> T generateStructured(StructuredPrompt req, Class<T> targetType);
    /** 批量文本向量化，返回等长浮点向量列表 */
    List<float[]> embed(List<String> texts);
    /** 音频转文字（带时间戳片段） */
    TranscriptResultDTO transcribeAudio(String localFilePath);
    /** 视频/图片关键帧多模态内容理解 */
    List<FrameSummaryDTO> analyzeKeyframes(String localMediaPath);
}

public interface TaskEventPublisher {
    /** 创建统一异步任务并落库，返回全局唯一 taskId */
    String createTask(String projectId, TaskType type, String initMessage);
    /** 更新任务状态并通过 SSE 实时广播给对应 projectId 的前端订阅者 */
    void updateProgress(String taskId, TaskStatus status, int progress, String message, Object payload);
}
```

### 5.2 REST / SSE 接口清单

| Method | REST / SSE 路径 | 核心入参 | 响应数据 / 事件 | 关键错误码 |
| --- | --- | --- | --- | --- |
| `POST` | `/api/projects` | `name`, `subject` | `ProjectDTO`（含 `projectId`） | `40001` 参数非法 |
| `GET` | `/api/projects` | 无（按当前教师过滤） | `List<ProjectDTO>` | `40101` 未授权 |
| `GET` | `/api/projects/{projectId}/events` | Path: `projectId` | `text/event-stream`（`task_update` 事件流） | `40401` 项目不存在 |
| `GET` | `/api/tasks/{taskId}` | Path: `taskId` | `AsyncTaskDTO`（轮询/断线兜底） | `40402` 任务不存在 |
| `POST` | `/api/audio/transcribe` | `MultipartFile audio` | `TranscriptResultDTO`（纯文本 + 时长） | `50202` 转写失败 |

---

## 六、分阶段验收标准（Milestones）

| 阶段 | 核心交付物 | 可量化验收标准 |
| --- | --- | --- |
| **M1（第 1 周前半）** | 仓库底座 + `common-contract` + Mock 套件 | 全员拉取仓库后执行 `mvn clean test` 一次通过；Swagger 页面可展示 5 个区块的占位/Mock 接口；`app.ai.mock=true` 下模型接口返回合法测试数据。 |
| **M2（第 2 周）** | 真实模型适配 + SSE 总线 + 前端 4 个 Tab 骨架 | 配置真实 API Key 后可正常对话与向量化；调用 `TaskEventPublisher.updateProgress()` 后前端浏览器 1 秒内收到 SSE 事件并刷新页面；前端在全 Mock 后端下完整跑通 4 个 Tab 交互。 |
| **M3（第 3 周）** | 全组关 Mock 联调与端到端演示 | 按区块 `1 → 2/4 → 3 → 5` 顺序逐一关闭 Mock 开关，最终在前端完整演示“传课件→聊天澄清→生成课时→改字与导出→断点调试”全链路无控制台致命报错。 |

---

## 七、团队协作红线

1. **代码模块物理隔离**：所有人只能在自己负责的 Maven 子模块目录下开发。跨模块调用严禁直接 `import` 他人的 `Impl`、`Controller` 或 `Mapper`，必须只通过公共契约模块 `common-contract` 中定义的 Java Interface 和 DTO 通信。
2. **数据库表前缀隔离**：每个区块独立建表、独立读写，严禁跨模块执行 SQL JOIN 查询他人表。若需他人数据，必须调用对方暴露的 Java 契约接口。
3. **契约优先与 Mock 并行**：第 1 阶段（前 2~3 天）全员共同定稿 `common-contract` 接口，且每个接口提供方必须交付一个 `@Profile("mock")`（或条件开关）假实现。开发期通过开关本地跑通自己的真实逻辑 + 别人的 Mock 逻辑，零阻塞并行。
4. **Git 分支与 PR 纪律**：每人从 `main` 拉取独立特性分支（`feat/block1` ~ `feat/block5`）。任何对 `common-contract` 的修改必须提交 Pull Request，并由组长及至少 1 名调用方成员 Review 通过后方可合入。
