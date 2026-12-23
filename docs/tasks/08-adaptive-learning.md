# 区块 8 任务书：自适应学习状态机、理解判断与精准续接引擎（`block8-adaptive-learning`）

## 一、模块元信息与边界

- **Maven 模块**：`backend/block8-adaptive-learning`（包路径 `com.teacherai.block8.*`）
- **数据库表前缀**：`learn_`（`learn_session`、`learn_mastery`、`learn_quiz_attempt`，建表脚本：`docs/sql/08_learn.sql`）
- **依赖边界**：仅依赖 `common-contract` 及 Spring Boot Web/JPA/SpringDoc；消费 Block 6（`PublishedCourseQueryService`）、Block 4（`LessonSnapshotQueryService`）、Block 7（`StudentQaQueryService`）、Block 1（`ModelAdapterClient`、`ActorContextProvider`），依赖图严格无环（DAG）。

## 二、核心状态机与架构设计

### 1. 八态显式学习状态机（定义于 `common-contract/LearningContracts.LearningState`）

```text
IDLE → PLAYING ⇄ PAUSED → ANSWERING → ASSESSING → SUPPLEMENTING → RESUMING → PLAYING → COMPLETED
                                           │               ▲
                                           └── UNDERSTOOD ─┴── (小测通过 / 达补讲上限 / 跳过) ──→ RESUMING
```

每次状态变迁必须通过 `LearningState.canTransitionTo(target)` 校验，非法流转直接抛 `40007 INVALID_LEARNING_TRANSITION`。

### 2. 模块内职责拆分（杜绝单体大 Service）

- **`UnderstandingAssessmentEngine`（理解评估与教学策略引擎）**：
  - 提示词模板抽离至 `resources/prompts/understanding_assess.txt`。
  - 结合学生显式反馈按钮（`UNDERSTOOD` / `PARTIAL` / `NOT_UNDERSTOOD` / `CONTINUE` / `SKIP`）、追问语义与近期多轮问答综合判断三档理解度。
  - 自适应教学策略：
    - `UNDERSTOOD` → 直接进入 `RESUMING` 并生成贴合上下文的自然衔接过渡语（`buildResumeBridge`）。
    - `PARTIAL` → 进入 `SUPPLEMENTING`（`EXAMPLE_AND_SIMPLIFY`），给出通俗类比与具体步进案例（如二分查找 `[1,3,5,7]` 查 `7` 对比 `left=mid` 死循环与 `left=mid+1` 收敛）。
    - `NOT_UNDERSTOOD` → 进入 `SUPPLEMENTING`（`PREREQUISITE_AND_QUIZ`），给出前置知识铺垫 + 具体案例 + 一道可交互判分的针对性小测 `MiniQuizDTO`。
    - **防无限补讲护栏**：每个知识点最多补讲 `maxSupplementRounds = 2` 轮，超限后强制触发 `FORCE_CONTINUE_GUARD`（`guardReached=true`）并平稳切换 `RESUMING`，避免死循环。
- **`AdaptiveLearningService`（权威状态机与持久化协调器）**：
  - **精确书签与原始锚点保护**：记录 `versionId`、`scriptId`、`blockId`、`knowledgePoint`、`segmentIndex`、`sentenceIndex`、`offsetMs`、`playbackRate`；仅在 `resumeAnchor` 为空时锁定中断现场，多轮追问或连续补讲绝不覆盖原始讲授锚点！
  - **数据库级乐观并发锁**：所有变更操作通过条件更新 `where session_id=:id and student_id=:student and state_version=:version` 原子递增 `state_version`，携带过期 `expectedStateVersion` 直接抛 `40904 LEARNING_STATE_CONFLICT`，防止过期异步响应覆盖当前状态。
  - **防重复播放与跳段**：`completedSegmentIds` 严格去重并校验属于当前脚本真实段，准确计算 `progressPercent`。
  - **刷新/断线恢复与多学生隔离**：全状态、书签、补讲卡与掌握度持久化在 `learn_*` 表，页面刷新或重进调用 `startOrResume` 即可精准恢复；跨学生访问严格返回 `40300 FORBIDDEN`。
  - **随堂练习与补讲小测统一判分**：记录至 `learn_quiz_attempt` 并实时刷新 `learn_mastery`（`NOT_STARTED`/`IN_PROGRESS`/`NEEDS_REVIEW`/`MASTERED`、掌握分 0–100、打断/补讲/测验统计）。

## 三、数据表设计（`docs/sql/08_learn.sql`）

- `learn_session`：学习会话全状态、书签 JSON、原始锚点 JSON、`state_version`、补讲轮次、活跃补讲卡 JSON、衔接过渡语、已完成段列表。
- `learn_mastery`：唯一键 `(session_id, block_id)`，记录每知识点掌握状态与 `0..100` 掌握分及互动计数。
- `learn_quiz_attempt`：持久化每次小测与随堂练习作答明细。

## 四、核心 REST 接口（`/api/learning/sessions`）

| 方法与路径 | 说明 |
|---|---|
| `POST /api/learning/sessions` | 启动新学习或精准恢复上次学习会话 |
| `GET /api/learning/sessions` | 获取当前学生全部学习进度列表（支持 `?publicationId=`） |
| `GET /api/learning/sessions/{sessionId}` | 获取单个会话完整状态、书签与掌握度 |
| `POST /api/learning/sessions/{sessionId}/playback` | 播放/暂停/进度上报/上一节/下一节/重讲/完段 |
| `POST /api/learning/sessions/{sessionId}/interrupt` | 实时打断讲授并锁定原始播放锚点 |
| `POST /api/learning/sessions/{sessionId}/assess` | 理解度评估与自适应补讲/续接决策 |
| `POST /api/learning/sessions/{sessionId}/quiz-submit` | 提交补讲小测或课件内置随堂练习并更新掌握度 |
| `POST /api/learning/sessions/{sessionId}/resume` | 精准恢复原讲授位置并返回衔接过渡语 |
| `GET /api/learning/sessions/{sessionId}/mastery` | 获取知识点掌握度可视化数据 |

## 五、自动化测试与验收标准

- **独立集成单测（含 H2 真数据库）**：`backend/block8-adaptive-learning/src/test/java/com/teacherai/block8/AdaptiveLearningModuleTest.java`
- **验收命令**：`mvn -f backend/pom.xml -pl common-contract,block8-adaptive-learning -B test`
- **验收标准**：
  1. 完整走通 7 态闭环并在续接后精确恢复原 `segmentIndex`、`sentenceIndex`、`offsetMs`；
  2. 连续追问/补讲不覆盖最初 `resumeAnchor`；
  3. 达到 2 轮补讲上限触发 `FORCE_CONTINUE_GUARD`；
  4. 过期 `expectedStateVersion` 返回 `40904 LEARNING_STATE_CONFLICT`；
  5. 补讲小测答对自动更新掌握度至 `MASTERED` 并流转至 `RESUMING`；
  6. 跨学生访问返回 `40300 FORBIDDEN`，通过 `ArchitectureGuardrailTest`（表前缀严格为 `learn_`）。
