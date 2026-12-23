# 区块 7 任务书：学生实时打断与多轮上下文答疑引擎（`block7-realtime-qa`）

## 一、模块元信息与边界

- **Maven 模块**：`backend/block7-realtime-qa`（包路径 `com.teacherai.block7.*`）
- **数据库表前缀**：`qa_`（`qa_conversation`、`qa_turn`，建表脚本：`docs/sql/07_qa.sql`）
- **物理隔离红线**：与教师备课对话表 `chat_*`（Block 3）彻底隔离，防止学生提问污染教师备课上下文；仅依赖 `common-contract`，严禁引用 `block1~6`、`block8` 内部实现类。
- **对外提供契约**：实现 `com.teacherai.contract.qa.StudentQaQueryService`（供 Block 8 读取学生近期多轮答疑记录与知识点打断频次，无循环依赖）。
- **消费契约**：`PublishedCourseQueryService`（Block 6）、`LessonSnapshotQueryService`（Block 4）、`KnowledgeRetrievalService`（Block 2）、`ModelAdapterClient`（Block 1）、`ActorContextProvider`（Block 1）。

## 二、核心职责与实现清单

1. **上下文与真实证据装配器（`QaContextAssembler`）**
   - 提示词模板抽离至 `resources/prompts/student_qa_answer.txt`。
   - 校验目标课程已发布（否则抛 `40409 COURSE_NOT_PUBLISHED`），读取锁定版本的不可变 `LessonSnapshotDTO`，定位当前讲授区块 `LessonBlockDTO` 及完整代码段（例如二分查找 `left = mid + 1`）。
   - 调用 Block 2 `KnowledgeRetrievalService.searchEvidence` 检索真实资料切片，并结合分数阈值与关键词重合度进行严格过滤。
   - **反幻觉引用机制**：仅输出真实 `KB_CHUNK`（含资料名、页码/幻灯片定位、片段摘要）与当前课件 `LESSON_BLOCK` 引用；若资料与当前课件均未覆盖该问题，强制置 `evidenceInsufficient=true` 并输出诚实提示（`evidenceNotice`），**严禁伪造引用来源**。
2. **多轮流式答疑服务（`StudentQaService`）**
   - 支持四种教学追问模式：`QUESTION`（实时提问）、`FOLLOW_UP`（连续追问）、`EXAMPLE`（举例解释）、`REPHRASE`（换一种方式讲解）。
   - 支持文字与语音转写输入（`TEXT` / `VOICE`）。
   - 基于有界线程池（`core=4, max=8, queue=128`，支持 ≥10 人并发）和 `ModelAdapterClient.streamChat` 提供真实 SSE 流式输出，依次推送 `qa_start` → `qa_citations` → `qa_delta`（逐片增量）→ `qa_done`（完整持久化对象） / `qa_error`。
   - 严格多学生数据隔离：基于 `ActorContextProvider.currentStudentId()` + 唯一索引 `(student_id, learning_session_id)`，任何跨学生读写请求直接拦截并返回 `40300 FORBIDDEN`。
3. **REST/SSE 控制器（`StudentQaController`）**
   - 提供同步兜底接口与 SSE 流式接口，并支持学生回看本人历史答疑轮次。

## 三、数据表设计（`docs/sql/07_qa.sql`）

- `qa_conversation`：主键 `conversation_id`，唯一索引 `(student_id, learning_session_id)`，记录 `publication_id`、`project_id`、`version_id`、`turn_count`。
- `qa_turn`：主键 `turn_id`，关联 `conversation_id`、`learning_session_id`、`student_id`，记录 `block_id`、`knowledge_point`、`mode`、`question`、`answer`、`citations_json`、`evidence_insufficient`、`evidence_notice`。

## 四、核心 REST / SSE 接口

| 方法与路径 | 类型 | 说明 |
|---|---|---|
| `POST /api/student/qa/ask` | REST | 同步多轮上下文答疑并持久化 |
| `POST /api/student/qa/ask/stream` | SSE (`text/event-stream`) | 实时流式输出答疑（`qa_start`/`qa_citations`/`qa_delta`/`qa_done`） |
| `GET /api/student/qa/sessions/{learningSessionId}/turns` | REST | 查询当前学生在该学习会话中的多轮问答历史 |
| `GET /api/student/qa/turns/{turnId}` | REST | 查询当前学生单条答疑详情 |

## 五、自动化测试与验收标准

- **独立单测**：`backend/block7-realtime-qa/src/test/java/com/teacherai/block7/RealtimeQaModuleTest.java`
- **验收命令**：`mvn -f backend/pom.xml -pl common-contract,block7-realtime-qa -B test`
- **验收标准**：
  1. 二分查找场景提问“为什么这里要使用mid+1？”时上下文包含真实代码与 RAG 切片引用；
  2. 多轮 `FOLLOW_UP`/`EXAMPLE`/`REPHRASE` 自动携带学生前序对话且零依赖教师 `chat_*`；
  3. 超纲问题诚实标记 `evidenceInsufficient=true` 且 `citations=[]`；
  4. 跨学生访问返回 `40300 FORBIDDEN`，空问题返回 `40003 EMPTY_MESSAGE`，未发布课程返回 `40409`；
  5. 通过 `ArchitectureGuardrailTest`（零跨块引用、表前缀严格为 `qa_`）。
