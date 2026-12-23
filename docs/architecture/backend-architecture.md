# Teacher-AI 九区块架构设计与代码讲解指南（A12 互动智课版）

> 本文档面向 **九区块模块化开发** 与 **服创大赛 A12《基于泛雅平台的 AI 互动智课生成与实时问答系统》答辩走查**，完整呈现 10 个后端 Maven 子模块（`common-contract` + `block1~8` + `app-bootstrap`）与 Block 9 前端独立学生端的物理边界、跨模块契约矩阵、八态学习状态机及泛雅平台集成架构。

---

## 一、总体架构与九区块物理隔离

后端采用 **Spring Boot 4.2 + JDK 21 + Maven 多模块物理隔离（Modular Monolith）** 架构，前端采用 **Vue 3 + Vite 8 + Element Plus** 双角色空间架构：
- **编译期硬隔离**：`block1 ~ block8` 在各自的 `pom.xml` 中 **仅允许依赖 `common-contract`**，彼此之间严禁引用内部实现类（`Controller / Service / Entity / Repository`），且依赖关系严格构成无环有向图（DAG）。
- **数据库表前缀硬隔离**：每个后端区块独立管理自身数据表，严禁跨模块执行 SQL JOIN：`sys_`（Block 1）、`kb_`（Block 2）、`chat_`（Block 3）、`lesson_`（Block 4）、`sandbox_`（Block 5）、`lecture_`（Block 6）、`qa_`（Block 7）、`learn_`（Block 8）。
- **自动化架构守卫**：`app-bootstrap` 内置 `ArchitectureGuardrailTest`，每次 `mvn test` 自动扫描全部 `block1 ~ block8` 源码导入与全部 JPA `@Entity` 表前缀。
- **前端双空间解耦（Block 9）**：默认 `#/teacher` 保留原有三栏教师备课工作台；`frontend/src/student/` 承载独立学生选课门户（`#/student`）、AI 互动听课室（`#/student/course/:id`）与超星泛雅嵌入式页面（`#/embed/fanya/:id`）。

```mermaid
flowchart TB
    FE_T["教师备课工作台 (#/teacher)\n含 ScriptPublishView 脚本发布"]
    FE_S["Block 9: 独立学生端 (#/student, #/embed/fanya)\n选课 / 语音讲授 / 实时打断 / 自适应补讲 / 掌握度"]

    subgraph BOOT["app-bootstrap（唯一启动与聚合入口 / Swagger 聚合）"]
        APP["TeacherAiApplication + application.yml"]
    end

    subgraph CONTRACT["common-contract（零业务依赖 · 跨模块唯一通信契约）"]
        C1["common & tts & model & task:\nActorContext / TtsService / ModelAdapterClient(streamChat) / TaskEventPublisher"]
        C2["knowledge & lesson:\nKnowledgeRetrievalService / LessonVersionService / LessonSnapshotQueryService / LessonCodeQueryService"]
        C3["lecture & qa & learning:\nPublishedCourseQueryService / StudentQaQueryService / LearningState(8态)"]
    end

    subgraph TEACHER_BLOCKS["Block 1~5：基础底座与教师备课链路"]
        B1["block1-infra-ai (sys_)\n角色与泛雅鉴权 / SSE总线 / DeepSeek流式 / TTS适配与缓存"]
        B2["block2-knowledge-rag (kb_)\nPDF/PPTX/DOCX/Text解析 + 滑动窗口切片 + 混合RAG"]
        B3["block3-orchestration (chat_)\n教师多轮备课意图 + 学科感知编排"]
        B4["block4-lesson-export (lesson_)\n不可变快照 + 乐观锁 + HTML/PPTX/DOCX导出"]
        B5["block5-code-sandbox (sandbox_)\n受限Python断点沙箱 + 师生隔离与发布态校验"]
    end

    subgraph STUDENT_BLOCKS["Block 6~8：智课发布、实时答疑与自适应学习链路"]
        B6["block6-course-lecture (lecture_)\n结构化讲授脚本 + 版本锁定发布 + 泛雅集成API"]
        B7["block7-realtime-qa (qa_)\n学生隔离多轮答疑 + SSE流式 + 真实证据防幻觉"]
        B8["block8-adaptive-learning (learn_)\n8态学习状态机 + 理解评估 + 补讲小测 + 精准续接 + 掌握度"]
    end

    FE_T -->|"X-Teacher-Id"| BOOT
    FE_S -->|"X-Role: STUDENT / X-Student-Id / X-Fanya-*"| BOOT
    BOOT --> B1 & B2 & B3 & B4 & B5 & B6 & B7 & B8
    B1 -.实现.-> C1
    B2 -.实现.-> C2
    B4 -.实现.-> C2
    B6 -.实现.-> C3
    B7 -.实现.-> C3
    B6 -.调用.-> C1 & C2
    B7 -.调用.-> C1 & C2 & C3
    B8 -.调用.-> C1 & C2 & C3
    B5 -.调用.-> C1 & C2 & C3
```

---

## 二、跨模块契约依赖矩阵（九区块全集）

| 契约接口（`common-contract`） | 提供方模块 | 调用方模块 | 职责说明 |
| --- | --- | --- | --- |
| `ProjectOwnershipChecker` | `block1-infra-ai` | `block1/2/3/4/6` | 教师项目归属校验（40401/40300）及只读项目元信息查询 |
| `ActorContextProvider` | `block1-infra-ai` | `block5/6/7/8` | 统一解析教师/学生/泛雅平台身份上下文（含可选 HMAC-SHA256 验签） |
| `TaskEventPublisher` | `block1-infra-ai` | `block2/3/4/6` | 统一异步任务状态机落库与事务提交后 SSE 广播 |
| `ModelAdapterClient` | `block1-infra-ai` | `block2/3/4/6/7/8` | DeepSeek 同步对话、结构化 JSON、**SSE 真流式 `streamChat`**、向量化与转写 |
| `TtsService` / `TtsProvider` | `block1-infra-ai` | `block1/6` | 可配置真实语音合成（OpenAI 兼容 / Azure Neural）+ SHA-256 分段磁盘缓存 + 未配置诚实降级 |
| `KnowledgeRetrievalService` | `block2-knowledge-rag` | `block3/4/6/7` | 混合 RAG 证据检索（含页码/幻灯片定位）与 `chunkId` 真伪白名单校验 |
| `LessonVersionService` | `block4-lesson-export` | `block3` | 候选课时质量门禁校验、不可变快照提交与多格式导出 |
| `LessonSnapshotQueryService` | `block4-lesson-export` | `block6/7/8` | 跨角色只读读取锁定版本的不可变 `LessonSnapshotDTO` |
| `LessonCodeQueryService` | `block4-lesson-export` | `block5` | 只读拉取代码块源码、推荐断点与实验变体 |
| `PublishedCourseQueryService` | `block6-course-lecture` | `block5/7/8` | 查询已发布智课、锁定脚本与编程沙箱开放策略（非编程课恒禁） |
| `StudentQaQueryService` | `block7-realtime-qa` | `block8` | 读取学生独立隔离的近期多轮答疑与知识点打断次数（无循环依赖） |

---

## 三、自适应学习八态状态机（Block 8 核心）

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> PLAYING: 开始讲授
    PLAYING --> PAUSED: 暂停 / 切段
    PAUSED --> PLAYING: 继续
    PLAYING --> ANSWERING: 实时打断 (锁定原始 resumeAnchor)
    PAUSED --> ANSWERING: 暂停态提问
    ANSWERING --> ASSESSING: 提交理解度评估
    ASSESSING --> RESUMING: UNDERSTOOD / SKIP
    ASSESSING --> SUPPLEMENTING: PARTIAL (举例简化) / NOT_UNDERSTOOD (前置知识+互动小测)
    SUPPLEMENTING --> ANSWERING: 继续追问 (严守原始 resumeAnchor 不覆盖)
    SUPPLEMENTING --> ASSESSING: 再次反馈
    SUPPLEMENTING --> RESUMING: 小测通过 / 达2轮补讲上限护栏 / 主动跳过
    RESUMING --> PLAYING: 播报自然衔接过渡语 + 精确恢复原段原句位置
    PLAYING --> COMPLETED: 全部讲授段完成
```

**并发与抗错机制**：
1. 服务端 `learn_session.state_version` 通过条件 SQL `UPDATE` 实施数据库级乐观并发锁，陈旧请求返回 `40904 LEARNING_STATE_CONFLICT`。
2. 前端 `useNarrationPlayer` 维护单调 `playbackEpoch`、`useStudentSession` 维护请求序号与 `isStaleStateUpdate`，彻底阻止过期 SSE 块、陈旧 TTS 音频或慢响应覆盖最新状态。
3. 原始 `resumeAnchor` 仅在首次打断时写入，经历任意轮次追问、补讲和小测均不被覆写，确保续接精确回到原讲授位置。

---

## 四、泛雅平台轻量化集成架构

- **嵌入式入口**：`/#/embed/fanya/{publicationId}?fanyaUserId=...&fanyaCourseId=...` 自动进入沉浸嵌入模式，隐藏冗余顶栏，基于 CSS `@container` 与 `100dvh` 同时适配泛雅 PC Web `<iframe>` 与学习通移动端。
- **身份对接**：支持 `X-Fanya-User-Id`、`X-Fanya-Role`、`X-Fanya-Course-Id` 及生产级 `X-Fanya-Timestamp` + `X-Fanya-Signature`（HMAC-SHA256 防篡改与防重放）。
- **标准化异步 API**：通过 `/api/fanya/capabilities`、`/api/fanya/courses/{id}/embed-config`、`/api/fanya/courses/{id}/script-async`、`POST /api/projects/{id}/materials` 与 `GET /api/tasks/{taskId}` 形成标准异步回调/轮询集成规范。

---

## 五、分模块文档与数据库脚本索引

- 任务书：`docs/tasks/01-infra-ai-workbench.md` ~ `docs/tasks/09-student-frontend.md`
- 迁移脚本：`docs/sql/01_sys.sql` ~ `docs/sql/08_learn.sql`
- 开放接口文档：`docs/api/smart-course-api.md`
- 部署与环境变量：`docs/deployment-and-env.md`、`.env.example`
- A12 性能与准确率评测：`eval/a12-benchmark/README.md`、`eval/a12-benchmark/run_a12_benchmark.py`
