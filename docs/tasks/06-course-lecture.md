# 区块 6 任务书：课程发布与 AI 结构化讲授脚本引擎（`block6-course-lecture`）

## 一、模块元信息与边界

- **Maven 模块**：`backend/block6-course-lecture`（包路径 `com.teacherai.block6.*`）
- **数据库表前缀**：`lecture_`（`lecture_publication`、`lecture_script`，建表脚本：`docs/sql/06_lecture.sql`）
- **依赖边界**：仅依赖 `common-contract` 及 Spring Boot Web/JPA/SpringDoc；**严禁**直接引用 `block1~5`、`block7~8` 内部实现类，严禁跨模块 SQL JOIN。
- **对外提供契约**：实现 `com.teacherai.contract.lecture.PublishedCourseQueryService`（供 Block 5、Block 7、Block 8 只读查询发布态、讲授脚本及编程沙箱开放策略）。
- **消费契约**：`ProjectOwnershipChecker`（Block 1）、`TtsService`（Block 1）、`TaskEventPublisher`（Block 1）、`ModelAdapterClient`（Block 1）、`ActorContextProvider`（Block 1）、`KnowledgeRetrievalService`（Block 2）、`LessonSnapshotQueryService`（Block 4）。

## 二、核心职责与实现清单

1. **结构化讲授脚本生成（`LectureScriptGenerator`）**
   - 提示词模板抽离至 `resources/prompts/lecture_script_generate.txt`。
   - 基于 `LessonSnapshotDTO` 全部区块及 Block 2 真实 RAG 证据生成结构化中文口语讲授脚本，完整覆盖六类角色：`OPENING`（开场白）、`EXPLANATION`（知识点讲解）、`EXAMPLE`（案例拆解）、`TRANSITION`（过渡语）、`INTERACTIVE_QUESTION`（互动提问）、`SUMMARY`（总结）。
   - 自动执行按句拆分（`splitSentences`）并估算逐句时长（`estimatedDurationMs`），提取编程课关键代码行与推荐断点作为 `focusCodeLines`。
   - 严格引用白名单过滤：仅保留真实快照或 `KnowledgeRetrievalService.verifyChunkIds` 验证通过的 `citedChunkIds`，严禁伪造来源。
   - 模型未配置或异常时降级至确定性结构化脚本引擎，保障零阻塞可用。
2. **教师脚本编辑与不可变版本发布（`CourseLectureService`、`TeacherLectureController`）**
   - 教师可针对任意历史或最新不可变课件版本生成、预览、编辑并保存讲授脚本（`DRAFT` / `APPROVED`），保存后自动重算逐句拆分与总时长。
   - 发布课程时精确锁定 `versionId`、`versionNo` 与 `activeScriptId`，根据 `hasRunnableCode(snapshot)` 自动计算 `allowCodeSandbox`（数学、语文等非编程课恒为 `false`）。
   - **版本隔离保障**：教师后续在 Block 4 修改课件生成 `v(N+1)` 时，已发布课程及学生学习记录仍锁定原 `vN` 不可变快照，不会被意外覆盖；支持将旧发布记录下线归档（`ARCHIVED`）。
3. **学生选课目录与泛雅平台标准化集成（`StudentCourseController`、`FanyaIntegrationController`）**
   - 学生仅可访问 `PUBLISHED` 状态智课，支持按学科、关键词筛选，一次性返回课程元信息、不可变课件快照、结构化讲授脚本及真实 TTS 能力状态。
   - 提供泛雅平台嵌入配置接口（`/#/embed/fanya/{publicationId}`）、有界线程池驱动的异步脚本刷新接口（返回 `taskId`）及 A12 开放能力清单接口（`>=10` 个标准化端点）。
4. **演示初始化（`DemoPublicationInitializer`）**
   - 仅在 `app.infra.seed-demo-project=true` 且发布表为空、演示项目存在快照时幂等发布默认演示课程，不覆盖真实用户数据。

## 三、数据表设计（`docs/sql/06_lecture.sql`）

- `lecture_publication`：主键 `publication_id`，关联 `project_id`、`version_id`、`active_script_id`，含 `status`、`allow_code_sandbox`、`segment_count`、`estimated_minutes`、`published_at`。
- `lecture_script`：主键 `script_id`，关联 `project_id`、`version_id`，含 `status`、`total_estimated_seconds`、`script_json`（LONGTEXT）。

## 四、核心 REST 接口

| 方法与路径 | 角色 | 说明 |
|---|---|---|
| `POST /api/teacher/projects/{projectId}/versions/{versionId}/scripts/generate` | 教师 | 基于指定不可变版本生成结构化讲授脚本 |
| `GET /api/teacher/projects/{projectId}/versions/{versionId}/scripts` | 教师 | 查询该版本全部讲授脚本 |
| `GET /api/teacher/scripts/{scriptId}` | 教师 | 获取讲授脚本详情 |
| `PUT /api/teacher/scripts/{scriptId}` | 教师 | 编辑保存讲授脚本并自动重算分句时长 |
| `POST /api/teacher/publications` | 教师 | 锁定版本与脚本发布智课 |
| `GET /api/teacher/projects/{projectId}/publications` | 教师 | 查询项目发布历史 |
| `POST /api/teacher/publications/{publicationId}/archive` | 教师 | 归档下线指定发布记录 |
| `GET /api/student/courses` | 学生 | 浏览已发布智课目录（支持学科/关键词筛选） |
| `GET /api/student/courses/{publicationId}` | 学生 | 获取完整智课包（发布信息+快照+脚本+TTS状态） |
| `GET /api/student/courses/{publicationId}/script` | 学生 | 获取已发布课程讲授脚本 |
| `GET /api/fanya/courses` | 泛雅 | 获取泛雅可嵌入智课清单 |
| `GET /api/fanya/courses/{publicationId}/embed-config` | 泛雅 | 获取嵌入式页面配置与参与方上下文 |
| `POST /api/fanya/courses/{publicationId}/script-async` | 泛雅/教师 | 异步刷新脚本并立即返回 `taskId` |
| `GET /api/fanya/capabilities` | 泛雅 | 返回 A12 开放接口清单与集成能力 |

## 五、自动化测试与验收标准

- **独立单测**：`backend/block6-course-lecture/src/test/java/com/teacherai/block6/CourseLectureModuleTest.java`
- **验收命令**：`mvn -f backend/pom.xml -pl common-contract,block6-course-lecture -B test`
- **验收标准**：
  1. 编程课脚本含 6 类角色及有效 `focusCodeLines`，过滤掉一切伪造 `citedChunkIds`；
  2. 数学/语文等非编程课 `allowCodeSandbox=false`；
  3. 教师编辑脚本后自动重算分句与时长，定稿状态 `APPROVED` 持久化；
  4. 多版本发布互不覆盖，归档后学生访问返回 `40409 COURSE_NOT_PUBLISHED`；
  5. 通过 `ArchitectureGuardrailTest`（零跨块引用、表前缀严格为 `lecture_`）。
