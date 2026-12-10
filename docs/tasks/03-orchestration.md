# MODULE 03｜区块 3：对话意图与教学编排引擎（Orchestration）

> **认领状态**：开放选岗
> **标签**：多轮状态机 + Prompt 工程 + 业务编排大脑

| 项目 | 说明 |
| --- | --- |
| 所属代码模块 | `block3-orchestration` |
| 推荐适配同学 | 逻辑思维清晰、对 Prompt 工程、状态机与系统流程编排感兴趣的同学 |
| 数据表前缀 | `chat_`（会话表、对话消息表、意图快照表） |
| 核心技术栈 | Spring Boot、状态机模式、Prompt 模板化管理、异步编排与自动重试 |
| 依赖外部模块 | 通过接口调用区块 1（模型/任务）、区块 2（检索）、区块 4（校验/保存） |
| 难度与工作量 | 技术难度 ★★★☆☆ \| 业务复杂度 ★★★★☆ \| 极度锻炼面向接口编程 |

---

## 一、模块定位与业务边界

区块 3 位于后端业务层的最核心位置，扮演“总调度官（Orchestrator）”的角色。教师在备课工作台输入的教学想法往往是模糊、零散的（例如“帮我备一节数据结构链表课”）。区块 3 先通过多轮对话补齐关键教学要素并锁定“意图快照”，再协调区块 2（找课件证据）、区块 1（按教学规则生成候选课时）和区块 4（校验合法性并渲染首版），完成从一句话想法到完整可预览课时的自动化编排。

### 边界防扯皮清单（明确做什么 & 不做什么）

- **【本模块必须做】**
  1. 备课会话创建与多轮上下文历史管理（含长对话摘要压缩）；
  2. 调用大模型提取结构化教学意图并识别待澄清项；
  3. 维护会话状态机（`COLLECTING → READY_TO_GENERATE → GENERATING → COMPLETED`）；
  4. 编写与维护教学规则模板（teach 规则，如导入/讲授/示例/练习结构要求）；
  5. 驱动完整生成编排流程，并在区块 4 校验失败时自动携带报错信息触发修复重试。
- **【本模块绝对不做】**
  - 不做音频转文字（前端先调区块 1 转写后再送文本进来）；
  - 不做文件解析与向量计算（只调区块 2 拿证据）；
  - 不直接管理课时版本号、不直接写 HTML/PPTX/DOCX 渲染导出（只调区块 4 完成校验与保存）。

---

## 二、详细功能实现清单

### 2.1 多轮对话管理与结构化意图提取

- **会话与上下文维护**：支持按项目创建多个备课会话，保存每轮 `USER` / `ASSISTANT` 消息。当历史消息超过 10 轮时，自动保留最近 4 轮原文 + 调用模型压缩早期对话为历史摘要，控制 Token 长度不超限。
- **结构化意图提取与增量合并**：每次教师发言后，将“历史摘要 + 当前意图草稿 + 最新发言”送交区块 1 的 `generateStructured()`，输出更新后的 `IntentSnapshotDTO`（包含：课题 `topic`、授课对象 `targetAudience`、课时长度 `durationMinutes`、核心知识点列表 `keyPoints`、绑定资料 IDs `boundMaterialIds`、是否包含代码互动 `needCodeDemo`、待澄清项 `missingFields`）。

### 2.2 缺项主动澄清与需求确认机制

- **必填项检查规则**：后端代码层强制校验核心必填项（至少包含：`topic`、`targetAudience`、`durationMinutes`、`keyPoints`）。只要存在缺项，会话状态保持 `COLLECTING`，向前端返回针对性的 1~2 个简短澄清问题（避免一次抛出冗长问卷）。
- **意图锁定与快照冻结**：当必填项齐全且教师点击“确认生成”时，将当前意图冻结为一条不可变的 `chat_intent_snapshot` 记录（防止生成中途对话修改导致数据错乱），状态置为 `GENERATING`，创建异步任务并立刻返回 `taskId`。

### 2.3 教学编排主链路与校验修复闭环（核心）

- **步骤 1 · 意图绑定检索（进度 20%）**：根据冻结的意图快照拼接检索词，调用区块 2 的 `KnowledgeRetrievalService.searchEvidence()`，拿到带 `chunkId` 与页码的证据片段列表。若绑定资料无命中证据，明确记录“无资料命中告警”而非静默编造。
- **步骤 2 · 规则组装与候选课时生成（进度 50%）**：将“意图快照 + 检索证据（带 `chunkId` 编号） + 预设教学规则（teach 规则 Prompt 模板，强约束大模型只能基于证据发挥，且必须在每个知识点块标注引用的 `chunkId`）”拼装后调用区块 1 生成候选 `LessonCandidateDTO`。
- **步骤 3 · 自动校验与自愈重试（进度 75%）**：将候选课时送交区块 4 的 `LessonVersionService.validateCandidate()`。若校验不通过（例如缺少必填块、引用了不存在的 `chunkId`、JSON 字段不合规），将校验错误清单回传给区块 1 执行“定向修复生成”，最多自动重试 2 次；仍失败则将任务标为 `FAILED` 并给出可读原因。
- **步骤 4 · 落库渲染与完成推送（进度 100%）**：校验通过后调用区块 4 的 `commitAndRenderHtml()` 保存首个不可变版本并生成预览地址，最后调用区块 1 的 `TaskEventPublisher` 推送完成事件（payload 含 `versionId` 与 `previewUrl`）。

---

## 三、核心技术要求与性能指标

| 要求类别 | 具体技术指标与实现规范 |
| --- | --- |
| 面向接口编程 | 区块 3 同时依赖区块 1、2、4，必须在开发期完全面向 `common-contract` 编程，通过 Spring 配置/Profile 切换 Mock/真实实现，确保哪怕其他模块一行未写也能独立跑通全流程。 |
| Prompt 工程规范 | 严禁将大段 Prompt 字符串硬编码在 Java 业务方法里，必须统一抽离到 `resources/prompts/` 目录下的模板文件（如 `intent_extract.txt`、`lesson_generate.txt`、`lesson_repair.txt`），方便调优与版本追踪。 |
| 状态机与幂等防重 | 同一个会话在 `GENERATING` 状态下禁止重复点击触发并发生成（返回 `40903` 任务进行中）；后台编排任务必须有明确的异常兜底，保证任何异常都不会让会话永远卡死在 `GENERATING`。 |
| 响应性能参考 | 单轮对话意图提取响应耗时 ≤ 5 秒（对齐赛题 A12 问答响应指标）；完整异步课时生成链路具备分阶段 SSE 进度推送（20% / 50% / 75% / 100%）。 |
| 幻觉抑制约束 | 教学生成 Prompt 必须强制要求模型输出引用来源 `chunkIds`，并在编排层核对非空，确保“强绑定当前课件上下文”。 |

---

## 四、数据存储设计（表前缀：`chat_`）

| 表名 | 核心字段 | 字段类型与约束 | 业务说明 |
| --- | --- | --- | --- |
| `chat_session` | `session_id`, `project_id`, `status`, `summary_text`, `active_intent_json`, `created_at`, `updated_at` | `VARCHAR(36) PK`, `VARCHAR(32)`, `TEXT`, `LONGTEXT` | 备课对话会话状态机与历史摘要存储 |
| `chat_message` | `msg_id`, `session_id`, `role`, `content`, `input_type`, `created_at` | `BIGINT PK`, `VARCHAR(36)`, `VARCHAR(16)`, `TEXT` | 多轮对话明细（role: `USER`/`ASSISTANT`; input_type: `TEXT`/`VOICE_TRANSCRIPT`） |
| `chat_intent_snapshot` | `snapshot_id`, `session_id`, `project_id`, `intent_json`, `task_id`, `result_version_id`, `created_at` | `VARCHAR(36) PK`, `LONGTEXT`, `VARCHAR(36)` | 触发生成时冻结的不可变意图快照，用于全链路审计追踪 |

---

## 五、接口契约规范

### 5.1 REST 接口清单（给前端调用）

| Method | REST 路径 | 核心入参 | 响应数据 | 关键错误码 |
| --- | --- | --- | --- | --- |
| `POST` | `/api/projects/{projectId}/sessions` | Path: `projectId` | `SessionDTO`（含 `sessionId`） | `40401` 项目不存在 |
| `GET` | `/api/sessions/{sessionId}/messages` | Path: `sessionId` | `List<ChatMessageDTO>` + 当前意图 | `40404` 会话不存在 |
| `POST` | `/api/sessions/{sessionId}/messages` | `content`, `inputType`, `boundMaterialIds[]` | `ChatReplyDTO`（回复文本、更新后意图、`missingFields`、`canGenerate`） | `40003` 消息为空 |
| `GET` | `/api/sessions/{sessionId}/intent` | Path: `sessionId` | `IntentSnapshotDTO` | `40404` 会话不存在 |
| `POST` | `/api/sessions/{sessionId}/generate` | `snapshotOverride`（可选微调） | `{ taskId, snapshotId }` | `40004` 意图缺项未补齐 / `40903` 生成中 |

### 5.2 核心 DTO 契约示意（纳入 `common-contract`）

```java
public record IntentSnapshotDTO(
    String topic,                   // 课题名称（必填）
    String targetAudience,          // 授课对象/学段（必填，如“大二计算机专业”）
    Integer durationMinutes,        // 课时时长（必填，如 45）
    List<String> keyPoints,         // 核心知识点列表（必填，至少 1 项）
    List<String> boundMaterialIds,  // 绑定的参考资料 ID 列表
    boolean needCodeDemo,           // 是否需要生成互动代码示例块
    List<String> missingFields      // 当前缺失的必填项清单（空列表代表可生成）
) {}
```

### 5.3 依赖的外部接口

- **区块 1**：`ModelAdapterClient`（`chat` / `generateStructured`）、`TaskEventPublisher`（`createTask` / `updateProgress`）。
- **区块 2**：`KnowledgeRetrievalService`（`searchEvidence`）。
- **区块 4**：`LessonVersionService`（`validateCandidate` / `commitAndRenderHtml`）。

---

## 六、独立自测策略与分阶段验收标准

| 阶段 | 核心交付物 | 可量化验收标准（含必测用例） |
| --- | --- | --- |
| **M1（第 1 周前半）** | 建表 SQL + 多轮会话与意图状态机（Mock 模型） | 模拟 3 轮对话：第 1 轮只说“讲二叉树”→ 返回缺项追问；第 2 轮补充“大二、45分钟、重点讲遍历”→ `missingFields` 清空且 `canGenerate=true`。 |
| **M2（第 2 周）** | 完整异步编排链路 + 校验失败自愈重试单测 | 编写 Mock 单元测试：故意让区块 4 首次 `validateCandidate()` 返回失败、第二次返回成功，验证编排引擎能自动携带错误清单重试修复并最终成功落库推送 SSE；验证连续 3 次失败后正确回滚状态为 `FAILED`。 |
| **M3（第 3 周）** | 全真实接口端到端联调 | 关闭区块 1/2/4 的 Mock，基于真实上传的课程 PDF 发起多轮备课对话，稳定生成带真实页码引用的课时首版并在前端弹出预览链接。 |

---

## 七、团队协作红线

1. **代码模块物理隔离**：所有人只能在自己负责的 Maven 子模块目录下开发。跨模块调用严禁直接 `import` 他人的 `Impl`、`Controller` 或 `Mapper`，必须只通过公共契约模块 `common-contract` 中定义的 Java Interface 和 DTO 通信。
2. **数据库表前缀隔离**：每个区块独立建表、独立读写，严禁跨模块执行 SQL JOIN 查询他人表。若需他人数据，必须调用对方暴露的 Java 契约接口。
3. **契约优先与 Mock 并行**：第 1 阶段（前 2~3 天）全员共同定稿 `common-contract` 接口，且每个接口提供方必须交付一个 Mock 假实现。开发期通过开关本地跑通自己的真实逻辑 + 别人的 Mock 逻辑，零阻塞并行。
4. **Git 分支与 PR 纪律**：每人从 `main` 拉取独立特性分支（`feat/block1` ~ `feat/block5`）。任何对 `common-contract` 的修改必须提交 Pull Request，并由组长及至少 1 名调用方成员 Review 通过后方可合入。
