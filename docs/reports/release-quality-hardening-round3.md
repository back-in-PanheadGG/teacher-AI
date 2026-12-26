# Teacher-AI 第三轮发布质量整改报告（独立 QA 复审定向修复）

- **项目仓库**：`C:\Users\bouyer\.gemini\antigravity\scratch\teacher-AI`
- **当前分支**：`feat/release-quality-hardening`
- **比较基线**：`origin/main`（`8aa07675d6fcd738a8485a8efed292e7ce13ca6d`，当前 `HEAD` 未变更，严守不擅自提交/推送/合并纪律）
- **审核依据**：`E:\workplace\teacher-review-8aa0767\review.md`、`E:\workplace\teacher-review-round2\review.md` 及第二轮独立 QA 原始探针证据目录（未对 QA 目录做任何改动）
- **前置报告**：`docs/reports/release-quality-hardening-round2.md`（未覆盖）

---

## 1. 总体整改结论

| 维度 | 总数 | 本轮完全关闭（代码 + 自动化实测） | 代码与自动化已闭环、外部视觉/环境待补验 | 待外部条件/用户确认 | 尚未解决 |
|---|---:|---:|---:|---:|---:|
| 第二轮新增回归（R1–R4） | 4 | **4**（R1、R2、R3、R4） | 0 | 0 | 0 |
| 第二轮部分修复问题（9 项） | 9 | **8**（P0-02、P0-03、P1-02、P1-03、P1-04、P1-05、P2-03、P2-05） | **1**（P2-06：POI 结构/文本完整性/分页/坐标边界已自动化闭环；本机无 LibreOffice/WPS，最终视觉渲染待人工查看样件） | 0 | 0 |
| 第二轮已关闭问题防回归（7 项） | 7 | **7**（P1-06、P2-01、P2-02、P2-04、P2-07、P2-08、P3-01；其中 P3-01 额外完成监听前拒启前移） | 0 | 0 | 0 |
| 待验收问题（2 项） | 2 | 0 | 0 | **2**（P0-01 干净副本与哈希核验通过、待用户确认提交；P1-01 静态 SQL/Compose 与 `persist` 重启通过、本机无 Docker 无法执行真实 MySQL 8.0 实跑） | 0 |
| 本轮新发现未处理问题 | 0 | — | — | — | **0** |

**复审建议**：
- **建议进入第三轮独立 QA 复审**（前提：用户先审阅并授权将工作树形成候选提交以关闭 `P0-01`，并在具备 Docker 与 Office/LibreOffice 的验收环境中补跑 `P1-01` MySQL 8.0 空卷初始化/重启及 `P2-06` 样件视觉核验）。
- 本轮全量自动化回归已从第二轮基线 **270 项（后端 240 + 前端 30）** 提升至 **293 项（后端 255 + 前端 38，0 失败、0 错误、0 跳过）**，且 6 组独立 QA 原始探针回放均由失败转为通过。

---

## 2. 4 组新增回归关闭矩阵

| 编号 | 原始复现结果 | 根因 | 修复文件及行号 | 修复前测试 | 修复后测试 | 剩余风险 | 状态 |
|---|---|---|---|---|---|---|---|
| **R1** 流式降级递归 | `Fallback.java` 上游 404 且 `maxRetries=0` 时输出 `requests=[stream, stream, stream]` 并触发 429 | `OpenAiCompatibleModelAdapterClient` 三参 `streamChat` 捕获 `StreamUnavailableException` 后调用 `ModelAdapterClient.super.streamChat`，后者分派回子类两参 `streamChat` 再次进入三参流式调用形成递归，并丢弃原 `cancelFlag` | `OpenAiCompatibleModelAdapterClient.java:180-255`；`ModelAdapterClient.java:36-60` | `ModelStreamingFallbackAndErrorTest` 复现 404/405/501/200 空流多次流式调用触发保护性 429；`Fallback.java` 输出 `[stream, stream, stream]` | `ModelStreamingFallbackAndErrorTest` 10 场景全过；`Fallback.java` 回放输出 `ok`、`requests=[stream, chat]`；首字后异常不重发、已取消不降级、两参兼容正常 | 未直连真实付费外部模型端到端压测（策略限制） | **已关闭** |
| **R2** 预览、下载、学生调试事件流 | `signed` 模式下教师预览 iframe、导出下载直链、学生调试 `EventSource` 均缺少可信凭证返回 `401` | 预览直接用 `<iframe :src>`、下载直接 `<a href>` / `window.open`、调试 SSE 使用原生 `new EventSource`（无法携带 `Authorization` 请求头） | `frontend/src/api/resourceClient.js:1-83`；`frontend/src/api/endpoints.js`；`frontend/src/components/artifact/LessonCanvasView.vue:60-260`；`frontend/src/composables/useEventStream.js:1-219`；`frontend/src/composables/useDebugSession.js:25-185`；`frontend/src/App.vue`；`backend/block4-lesson-export/src/main/java/com/teacherai/block4/controller/LessonController.java:112-135` | 未认证预览/下载/学生 SSE 均为 401，前端直连逻辑无法注入 `Authorization` 头 | `Round3HardeningIntegrationTest` 验证无凭据 401、签名教师预览 200 HTML、导出下载 200 DOCX/PPTX、跨教师 403、签名学生 SSE 200 `text/event-stream`；`round3Regressions.test.js` 验证 Fetch SSE 分片/UTF-8/多行 data/取消、预览 revision 防覆盖、中文文件名 RFC 5987 解析及 JSON 错误拒保存 | 无（未放宽任何受保护接口白名单） | **已关闭** |
| **R3** 路由身份丢失 | `verify.mjs` 输出 `before routing has auth true` → `after routing has auth false` | 学生端通过 hash 携带凭据进入目录后，`studentRouter.js` 选课重构 hash 清除了原始凭据，且缺乏受控会话保持 | `frontend/src/api/authContext.js:1-220`；`frontend/src/api/http.js`；`frontend/src/student/api/studentApi.js` | `round3Regressions.test.js` 复现选课跳转后 `Authorization` 为 `undefined`；`verify.mjs` 输出 `after routing has auth false` | 引入标签页级 `sessionStorage` + 内存受控会话（禁止写入 `localStorage`），建立后通过 `history.replaceState` 清理 URL 敏感参数，支持到期清理、401 清理、身份切换与师生角色隔离；`verify.mjs` 输出 `after routing has auth true`；`round3Regressions.test.js` 覆盖 hash/search/泛雅嵌入/返回/刷新/过期/换号/生产无回退 | 无 | **已关闭** |
| **R4** 数学函数可视化误判 | `Subjects.java` 输入 `初中数学：一次函数图像可视化`（`modelSuggested=false`）输出 `needCodeDemo=true` | `IntentRules.java` 中 `可视化.{0,8}函数\|函数.{0,8}可视化` 及裸“算法”被归入编程信号，导致非编程数学课程被强开代码演示 | `backend/block3-orchestration/src/main/java/com/teacherai/block3/service/IntentRules.java:15-165` | `IntentClassificationRegressionTest` L73 失败（返回 `true`）；`Subjects.java` 输出 `=> true` | `IntentClassificationRegressionTest` 覆盖全部 11 类对照场景（含初中一次函数、二次函数顶点、小学分数、语文找中心句、数字排序、竖式算法均 `false`；Python 冒泡/Java 二分/Python 绘函数/代码演示一次函数均 `true`；Python 理论明确不要代码 `false`）；`Subjects.java` 回放全部符合预期 | 与 P2-05 共用核心规则与测试（不重复计算工作量） | **已关闭** |

---

## 3. 9 项部分修复问题关闭矩阵

> 说明：**R4 与 P2-05 共用 `IntentRules.java` 核心意图规则修改**，但在下表分别交代各自验收要求（P2-05 额外覆盖全链路验证），不重复计算改动工作量。

| 编号 | 第二轮遗留问题 | 本轮修复要点与文件行号 | 自动化验证证据 | 当前状态 |
|---|---|---|---|---|
| **P0-02** 可信认证边界 | `trusted-gateway` 与 `signed` 分支边界不清，网关缺失主体/角色时可能回退客户端头或被其他凭据绕过 | `TeacherAuthInterceptor.java:44-260`：按 `authMode` 优先分流；`trusted-gateway` 强制先过网关密钥且**必须同时提供** `X-Auth-User` 与 `X-Auth-Role`，严禁客户端头/查询参数补齐，严禁签名令牌绕过网关校验，主体/角色/课程上下文冲突直接拒绝；保留 `signed` 签名令牌与泛雅签名及异步/异常 `finally` 清理 | `TeacherAuthInterceptorTest`（全量三模式矩阵：缺身份、缺网关主体、缺网关角色、认证来源冲突、主体冲突、跨项目/跨会话隔离、HTTP 与 SSE 一致性）及 `Round3HardeningIntegrationTest` 全部通过 | **已关闭** |
| **P0-03** 连续多句语音伪播 | 第一句正常完成后，第二句尚未收到 `onstart` 即显示 `playing=true / SPEAKING / 讲授中` | `useNarrationPlayer.js:66-380`、`useStudentSession.js`、`narrationEngine.js:90-145`、`LecturePlayerBar.vue`、`RealtimeQaDrawer.vue:4-25,180-220`、`StudentClassroomPage.vue`：每句朗读启动前无条件切回 `PREPARING`；仅当前有效实例 `onstart`/`playing` 可进入 `SPEAKING`；任意句未启动即 `onend` 均阻断段完成；全端 UI 统一复用 `describeEffectivePlaybackState`（区分讲授中/准备讲授/正在答疑/正在朗读回答/已暂停/语音不可用） | `verify.mjs` 回放：`sentence 2 before start: undefined false PREPARING 准备讲授`，`end without start => finished false`；`round3Regressions.test.js` 覆盖全部 15 类连续语音场景（含单句/多句等待/无 start 结束/超时/三句连续/暂停/切章/迟到回调/答疑互斥/暂停写回失败/卸载迟到/`COMPLETE_SEGMENT` 仅提交 1 次） | **已关闭**（注：真实桌面浏览器发声受无人工扬声器环境限制，已在第 9 节单列） |
| **P1-02** 历史脚本封存与并发边界 | 旧库中已发布但状态仍为 `DRAFT`、或已被替换但仍被学习记录引用的脚本仍可被原地覆盖；`synchronized` 锁早于数据库事务提交释放 | `LearningSessionQueryService.java`（新增只读契约 `existsByScriptId`/`findAllReferencedScriptIds`，严守 Block 6 不直查 Block 8 表）；`LearnSessionRepository.java` & `LearningSessionQueryServiceImpl.java`；`LectureScriptRepository.java`（`@Lock(PESSIMISTIC_WRITE)` `lockByScriptId`）；`CourseLectureService.java:165-295`（锁外置包住 `TransactionOperations` 确保先提交后放锁、编辑检查被引用脚本自动克隆新 ID、替换旧活跃脚本即时封存、启动 `ApplicationReadyEvent` 幂等封存历史被引用脚本） | `Round3HardeningIntegrationTest` 真实数据库集成测试验证：旧库 `DRAFT` 被学生会话引用 → 发布新脚本 B → 编辑 A 时克隆新脚本且 A 原文与学习记录零变化；并发编辑、并发发布/编辑、归档再编辑、历史版本恢复重生成全部通过 | **已关闭** |
| **P1-03** 学习会话、锚点与过期版本校验 | `expectedStateVersion` 可缺省导致过期覆盖；无 `resumeAnchor` 时未以当前书签约束；知识点可能被客户端篡改 | `LearningSessionQueryService.java`（向后兼容 12 参构造器 + 补齐 `currentSegmentIndex`/`resumeAnchorSegmentIndex`）；`QaContextAssembler.java:48-150` & `StudentQaService.java:132-235`（有锁定 `resumeAnchor` 以锁定锚点为准，无锚点以服务端 `currentBookmark` + 真实快照/脚本推导权威 blockId/segmentIndex/knowledgePoint，拒绝伪造知识点或错位锚点；旧客户端缺省 `expectedStateVersion` 时自动捕获请求起始服务端版本，模型返回后落库前复核版本冲突） | `StudentQaHardeningTest` 与 `Round3HardeningIntegrationTest` 验证锁定锚点一致/错误、无锚点按书签、伪造知识点拒绝、缺省版本号捕获、生成期间版本漂移拒落库、连续追问及并发首次答疑全部通过 | **已关闭** |
| **P1-04** SSE 取消传播与事务落库边界 | 事务写入期间收到取消信号时，仍可能提交完整正常答案 | `StudentQaService.java:245-470`：引入确定性 `RequestLifecycle` 状态机 + `TransactionSynchronization.beforeCommit` 原子提交门闩；取消信号向下穿透至 `OpenAiCompatibleModelAdapterClient`；事务提交前任何时刻取消均抛取消异常回滚事务，已提交后迟到取消不再误改终态；模型网络调用严格处于数据库事务外 | `StudentQaHardeningTest` 使用 `CountDownLatch` 确定性同步验证：首字前取消、输出中途取消、模型完成后事务前取消、**事务保存过程中取消（验证实际 DB 未提交）**、已提交后取消、末增量与取消竞态、断连立即新问、流式降级途中取消全部通过 | **已关闭** |
| **P1-05** 知识库在途任务重启恢复 | `activeTasksByMaterialId` 仅驻留内存，重启后旧 `taskId` 永久滞留 `PENDING/RUNNING` | `TaskEventPublisher.java`、`SysAsyncTaskRepository.java`、`TaskEventService.java`（利用既有 `sys_async_task.payload_json` 持久化 `materialId`，提供只读 `findIncompleteTasks`/`findTask`，严守 Block 2 不直查 `sys_async_task`）；`MaterialService.java:108-310` & `MaterialParseWorker.java` & 新增 `MaterialTaskRecoveryService.java:1-125`（应用启动幂等扫描未完成任务，原文件存在则沿用原 `taskId` 恢复解析、缺失则显式标记 `FAILED`；重启后重复上传同文件优先复用既有在途任务，支持失败后重试与跨项目隔离） | `Round3HardeningIntegrationTest` 跨 Spring 上下文持久化重启测试验证：未完成旧 `taskId` 重启后取得终态 `SUCCEEDED`、原文件缺失明确 `FAILED`、重复触发恢复幂等无重复切片、同文件跨项目隔离、失败后可重试 | **已关闭** |
| **P2-03** 统一流式与非流式错误映射 | `StatusCheck.java` 实测同一上游 HTTP 503：`stream http=502`、`chat http=503` | `OpenAiCompatibleModelAdapterClient.java:260-440`：统一 `mapUpstreamHttpStatus` 与 `isTimeoutThrowable`（区分 `HttpConnectTimeoutException`/`ConnectException` → `503` vs 读超时 → `504`）；同步 `executeWithRetry` 扩展捕获 `RestClientException` 解包根因链；保留取消语义与响应体脱敏 | `StatusCheck.java` 回放：`stream http=503`、`chat http=503`、`requests=[stream, chat]`；`ModelStreamingFallbackAndErrorTest` 覆盖 429/503/504/401/403/非预期响应/网络不可达/连接中断/读超时全矩阵一致 | **已关闭** |
| **P2-05** 普通学科禁用无关代码 | 普通数学函数可视化被误判为编程课，全链路可能透出无关代码块或调试按钮 | 与 R4 共用 `IntentRules.java:15-165` 修复，并补齐全链路验证（教师意图提取 → 多轮否定切换 → 冻结目标 → `LessonOrchestrator` → `LessonCandidateValidator` → 课件无 `CODE` 块/无隐藏 `codePayload` → 课程发布 → 学生端无无关调试入口） | `IntentClassificationRegressionTest` + `Round3HardeningIntegrationTest`（普通数学一次函数 45 分钟完整跨模块链路验证：无 `CODE` 块、无隐藏 `codePayload`、公式/课时/导出正常；Python 冒泡排序链路可正常开启并调试） | **已关闭** |
| **P2-06** Office 超长标题与首条学习目标溢出 | 封面标题高度存在固定上限且首条学习目标未做空间预算校验即直接塞入封面，易溢出遮挡 | `OfficeRenderer.java:585-745,830-980`：设定封面标题最小安全字号下限（18pt），超长标题按可用空间自动续页至 `课程标题（续）` 不截断；**第 1 条及后续所有学习目标**均执行可用空间计算，单条超长目标按句/字符预算分段续页至 `学习目标（续）`；同时支持超长 `OrderedItemBlock` 分段；保留第二轮长表格拆分与公式/代码块完整性 | `MathAndOfficeRegressionTest` 覆盖普通标题、超长中文标题、中英混排标题、首条超长目标、多条长目标、长标题+超长目标并存、长表头、单格超长表、长代码、嵌套 LaTeX；断言 DOCX/PPTX 可重开、全文零截断、每页形状 Y 边界无重叠越界；已在仓库外生成样件供人工视觉核验 | **代码与自动化已关闭；视觉排版待人工验收**（本机无 Office/WPS/LibreOffice CLI） |

---

## 4. 已关闭 7 项防回归矩阵

| 编号 | 功能模块 | 本轮是否改动 | 防回归验证结果 | 状态 |
|---|---|---|---|---|
| **P1-06** | Python 沙箱安全与配额 | 仅前端 SSE 接入认证头，后端沙箱内核未改动 | `block5-code-sandbox` 30/30 通过；`Round3HardeningIntegrationTest` 验证 Python 编程课授权沙箱创建、断点/单步/调试事件流、跨用户隔离及释放正常 | **保持关闭，无回归** |
| **P2-01** | 数学公式解析（`LatexMathParser`） | 未改核心解析器 | `block4-lesson-export` 54/54 通过（含全部既有数学公式回归集与嵌套 LaTeX 测试） | **保持关闭，无回归** |
| **P2-02** | Markdown 与 KaTeX 渲染安全 | 未改动 | `frontend` 38/38 测试中全部原有 Markdown/KaTeX/DOM/安全链接用例通过 | **保持关闭，无回归** |
| **P2-04** | ASR 配置解析（`AsrConfigResolver`） | 未改动 | `block1-infra-ai` 28/28 通过（含非本地无密钥不可用、本地免密、disabled 状态与独立性测试） | **保持关闭，无回归** |
| **P2-07** | 学生答疑补讲 | 未改补讲核心逻辑 | `block7-realtime-qa` 12/12 通过（多轮差异化讲解、去重、降级、轮次上限、书签恢复均通过） | **保持关闭，无回归** |
| **P2-08** | 课时预算与分配 | 未改动 | `block3-orchestration` 64/64 通过（30/40/45/60 分钟四项总和、旁白时长、超时预警均通过） | **保持关闭，无回归** |
| **P3-01** | `StartupConfigValidator` 启动校验 | **微调优化**（`StartupConfigValidator.java:33-85` 实现 `SmartInitializingSingleton` + `AtomicBoolean` 幂等保护，将校验前移至内嵌 Tomcat 绑定监听端口之前） | 打包 JAR 6 组非法 `prod` 实测全部以 `exitCode=1` 拒绝启动且 **`tomcatStartedBeforeReject=False`**；合法 `prod` 启动健康检查 `200`；`persist`/dev 与全量测试上下文均正常 | **保持关闭并已强化** |

---

## 5. 2 项待验收问题进展

### 5.1 P0-01：完整交付快照

- **当前交付清单统计**：
  - 本轮开始前工作树有效交付文件：**482 个**（与第二轮独立 QA 记录一致）。
  - 本轮新增交付文件：**6 个**（含 5 个源码/测试文件及本报告 `docs/reports/release-quality-hardening-round3.md`），当前有效交付文件总计 **488 个**。
  - `.gitignore` 已检查，排除 `target/`、`dist/`、`node_modules/`、`*.h2.db`/`*.mv.db`、私有 `.env` 等构建与运行产物。
  - 全量交付文件敏感密钥扫描：**0 处真实密钥/私有配置/构建产物混入**。
- **独立干净副本全量构建与哈希核验**：
  - 在仓库外独立目录构建干净副本（仅拷贝有效交付文件，不含 `.git`、`target`、`node_modules`、`dist`），SHA-256 逐文件比对 **0 差异**。
  - 干净副本实跑：`npm ci --no-audit --no-fund`（通过）→ `npm test`（**38/38 通过**）→ `npm run build`（通过）→ `mvn -f backend/pom.xml -B test`（**255/255 通过**）。
- **明确状态**：严格遵守“未经确认不得 `git add/commit/push/merge`”纪律，当前 `HEAD` 仍停留在 `origin/main`（`8aa0767`）。因此 **“可检出的候选提交已完成”仍标记为待用户确认提交，不宣称已闭环**。

### 5.2 P1-01：Docker Compose MySQL 8.0 部署

- **环境实测检查**：本机未安装 Docker / `docker compose`（`Get-Command docker` 无结果），严守“不得擅自安装 Docker、不得以其他数据库冒充 MySQL 8.0 验收”原则。
- **本机已完成核验**：
  1. 静态核验 `docker-compose.yml` 与 `docs/sql/01_sys.sql` 至 `08_learn.sql`：共 **18 张业务表**，表前缀严格遵循九区块边界（`sys_`、`kb_`、`chat_`、`lesson_`、`sandbox_`、`lecture_`、`qa_`、`learn_`）。
  2. 本轮第三轮整改 **0 新增/修改数据库表结构**（P1-05 复用 `sys_async_task.payload_json`，P1-02 复用既有 `lecture_script.status` 字段），不引入额外 DDL 迁移风险。
  3. 使用打包后的 `app-bootstrap` JAR 执行真实 `persist` 文件型 H2 独立双 JVM 冷重启持久化验证（见第 6.7 节），确认重启后数据完整保留。
- **明确状态**：**受环境限制未完成 MySQL 8.0 真实容器化验收**（空卷初始化、Hibernate `validate`、容器重启保留数据需在安装 Docker 的目标验收机执行）。

---

## 6. 修复前后实测证据

> 所有输出均已脱敏，不含任何真实 API Key、Token 或敏感用户凭据。

### 6.1 R1：模型流式不支持降级（独立 QA 探针 `Fallback.java`）

- **修复前**（`E:\workplace\teacher-review-round2\fallback.log`）：
  - `requests=[stream, stream, stream]`，触发保护性 HTTP 429 递归死循环风险。
- **修复后**（回放原始 `Fallback.java` 未作任何修改）：
  ```text
  INFO OpenAiCompatibleModelAdapterClient -- 上游不支持流式接口或返回空流（流式接口不支持 HTTP 404），降级执行单次非流式对话 scene=STUDENT_QA, model=deepseek-chat
  ok
  requests=[stream, chat]
  ```

### 6.2 P2-03：上游 HTTP 503 错误映射（独立 QA 探针 `StatusCheck.java`）

- **修复前**（`E:\workplace\teacher-review-round2\http503.log`）：
  - `stream http=502`、`chat http=503`（流式与非流式不一致）。
- **修复后**（回放原始 `StatusCheck.java`）：
  ```text
  WARN OpenAiCompatibleModelAdapterClient -- AI stream upstream returned HTTP 503 (raw response body suppressed from user-facing error)
  stream http=503
  WARN OpenAiCompatibleModelAdapterClient -- AI upstream returned HTTP 503 (raw response body suppressed from user-facing error)
  chat http=503
  requests=[stream, chat]
  ```

### 6.3 P0-03 & R3：连续多句语音与学生路由认证（独立 QA 探针 `verify.mjs`）

- **修复前**（`E:\workplace\teacher-review-round2\playback.log`）：
  - `sentence 2 before start: undefined true SPEAKING 讲授中`
  - `before routing has auth true` → `after routing has auth false`
- **修复后**（回放原始 `verify.mjs`）：
  ```text
  sentence 1 before start: undefined false PREPARING 准备讲授
  end without start => finished false
  sentence 2 before start: undefined false PREPARING 准备讲授
  end without start => finished false
  before routing has auth true
  after routing has auth true
  ```
- 补充 `round3Regressions.test.js` 实测：三句完整播放后 `COMPLETE_SEGMENT` 提交次数 `=== 1`；第 2 句无 `onstart` 直接 `onend` 或启动超时时 `COMPLETE_SEGMENT` 提交次数 `=== 0`。

### 6.4 R4 & P2-05：学科意图分类（独立 QA 探针 `Subjects.java`）

- **修复前**（`E:\workplace\teacher-review-round2\subjects.log`）：
  - `初中数学：一次函数图像可视化 model=false => true`
  - `语文：不要编程，只欣赏 Java 诗歌 model=false => true`
- **修复后**（回放原始 `Subjects.java`）：
  ```text
  初中数学：一次函数图像可视化 model=false => false
  查找中心句 model=false => false
  Python 冒泡排序 model=false => true
  语文：不要编程，只欣赏 Java 诗歌 model=false => false
  ```

### 6.5 R2 & P0-02：签名模式预览、导出下载、学生调试 SSE

- **修复前**（`E:\workplace\teacher-review-round2\smoke.log`）：
  - 前端预览 iframe、导出直链、学生调试 EventSource 均因缺失可信头返回 `401`。
- **修复后**（`Round3HardeningIntegrationTest` + `TeacherAuthInterceptorTest` + `round3Regressions.test.js`）：
  - 无凭据访问预览/下载/学生 SSE → 均保持 `401`（无白名单绕过）。
  - 有效签名教师预览自有课件 → `200 text/html`，前端通过 `fetch` 写入 `iframe :srcdoc` 且带 `revision` 防旧覆盖。
  - 有效签名教师下载 DOCX/PPTX → `200` 二进制流，支持中文 RFC 5987 文件名，JSON 错误体拒绝落盘为 Office 文件。
  - 其他教师越权访问 → `403`。
  - 有效签名学生通过 Fetch SSE 携带 `Authorization` 头连接沙箱事件流 → `200 text/event-stream`。

### 6.6 P1-02 / P1-04 / P1-05 / P2-06 持久化与内容完整性证据

- **P1-02 历史脚本**：`Round3HardeningIntegrationTest` 构造 `DRAFT` 状态旧脚本 A 并绑定学生学习会话，先同版本发布脚本 B，再编辑 A → 系统自动克隆新 `scriptId`（`sourceScriptId=A`），验证数据库中 A 原文与学生学习记录 100% 不变。
- **P1-04 取消落库**：`StudentQaHardeningTest` 通过 `CountDownLatch` 在事务保存阶段注入取消 → `beforeCommit` 门闩拦截并回滚事务，验证 `qa_turn` 未落盘未完成回答。
- **P1-05 知识库重启恢复**：`Round3HardeningIntegrationTest` 模拟解析中中断后新建应用上下文恢复 → 旧 `taskId` 由 `RUNNING` 转为终态 `SUCCEEDED`；缺失源文件任务明确转为 `FAILED`；再次触发恢复不产生重复切片。
- **P2-06 Office 导出与人工视觉样件**：
  - `MathAndOfficeRegressionTest` 验证超长中文/中英混排标题、首条即超长学习目标、长标题+超长目标同框场景下 DOCX/PPTX 文本 100% 保留、续页正确生成、形状边界无重叠越界。
  - 代表性人工视觉核验样件（生成于仓库外 scratch 目录，未混入 Git）：
    - `round3-sample-cover-overflow.pptx`（34,253 字节）
    - `round3-sample-cover-overflow.docx`（3,451 字节）

### 6.7 独立 JVM 冷重启持久化与生产 6 场景拒启实测

- **独立 JVM 冷重启持久化**（打包 JAR，`--spring.profiles.active=persist`）：
  - JVM #1（端口 `18941`）：签名教师 `POST /api/projects` 返回 `200`，随后终止 JVM #1。
  - JVM #2（端口 `18942`，复用同一 H2 文件数据库）：签名教师 `GET /api/projects` 返回 `200`，`persisted=True`。
- **生产 6 场景拒启 + 合法生产启动**（打包 JAR，`--spring.profiles.active=prod`）：
  - 6 组非法配置（`mock-enabled`、`in-memory-db`、`demo-auth`、`missing-signing-secret`、`placeholder-ai-key`、`trusted-gateway-missing-secret`）：全部 `exitCode=1`、`validatorFired=True`、**`tomcatStartedBeforeReject=False`**。
  - 合法 `prod` 配置：正常启动，健康接口返回 `200`。

---

## 7. 自动化测试结果

| 验证项 | 实际执行命令 | 通过 | 失败 | 错误 | 跳过 | 与第二轮基线对比 | 结论 |
|---|---|---:|---:|---:|---:|---|---|
| 后端全量单元测试与集成测试 | `mvn -f backend/pom.xml -B test` | **255** | 0 | 0 | 0 | +15（第二轮 240） | **PASS** |
| 后端多模块打包 | `mvn -f backend/pom.xml -B package -DskipTests` | 11 模块 | 0 | 0 | — | 保持通过 | **BUILD SUCCESS** |
| 前端全量测试（主仓库） | `cd frontend && npm test` | **38** | 0 | 0 | 0 | +8（第二轮 30） | **PASS** |
| 干净副本 `npm ci` | `npm ci --no-audit --no-fund` | 85 包 | 0 | 0 | — | 保持通过 | **PASS** |
| 干净副本前端测试 | `npm test` | **38** | 0 | 0 | 0 | +8 | **PASS** |
| 干净副本前端生产构建 | `npm run build` | dist 生成 | 0 | 0 | — | 保持通过（740ms） | **PASS** |
| 干净副本后端全量测试 | `mvn -f backend/pom.xml -B test` | **255** | 0 | 0 | 0 | +15 | **BUILD SUCCESS** |

**后端各模块明细（255 项）**：
- `block1-infra-ai`：28（+6）
- `block2-knowledge-rag`：27（=）
- `block3-orchestration`：64（+1）
- `block4-lesson-export`：54（+1）
- `block5-code-sandbox`：30（=）
- `block6-course-lecture`：8（=）
- `block7-realtime-qa`：12（+2）
- `block8-adaptive-learning`：3（=）
- `app-bootstrap`：29（+5，含 `ArchitectureGuardrailTest` 7/7 与 `Round3HardeningIntegrationTest` 5/5）

---

## 8. 本轮改动范围

> 以下为**第三轮净改动**（通过与第三轮开始前 SHA-256 快照比对精确得出，不混入前两轮已有改动）：**新增 6 个文件，修改 38 个文件，删除 0 个文件**。

### 8.1 第三轮新增文件（6 个）

1. `backend/block2-knowledge-rag/src/main/java/com/teacherai/block2/worker/MaterialTaskRecoveryService.java`（P1-05：启动幂等恢复在途解析任务）
2. `backend/block1-infra-ai/src/test/java/com/teacherai/block1/ai/ModelStreamingFallbackAndErrorTest.java`（R1 + P2-03：本地 HTTP 模拟服务 10+ 场景回归测试）
3. `backend/app-bootstrap/src/test/java/com/teacherai/Round3HardeningIntegrationTest.java`（R2/P0-02/P1-02/P1-03/P1-05/P2-05 跨模块真实上下文集成测试）
4. `frontend/src/api/resourceClient.js`（R2：纯 ESM 零 UI 认证预览/下载/SSE 请求辅助模块）
5. `frontend/test/round3Regressions.test.js`（R2 + R3 + P0-03：连续多句语音 15 场景、路由会话生命周期与认证预览下载/Fetch SSE 回归测试）
6. `docs/reports/release-quality-hardening-round3.md`（本第三轮整改报告）

### 8.2 第三轮修改文件（38 个）

- **契约层（`common-contract`，3 个）**：`ModelAdapterClient.java`、`LearningSessionQueryService.java`、`TaskEventPublisher.java`（全部采用 `default` 方法或保留旧构造器重载，100% 向后兼容）。
- **Block 1（`block1-infra-ai`，6 个）**：`OpenAiCompatibleModelAdapterClient.java`、`StartupConfigValidator.java`、`SysAsyncTaskRepository.java`、`TaskEventService.java`、`TeacherAuthInterceptor.java`、`TeacherAuthInterceptorTest.java`。
- **Block 2（`block2-knowledge-rag`，3 个）**：`KbMaterialRepository.java`、`MaterialService.java`、`MaterialParseWorker.java`。
- **Block 3（`block3-orchestration`，2 个）**：`IntentRules.java`、`IntentClassificationRegressionTest.java`。
- **Block 4（`block4-lesson-export`，3 个）**：`LessonController.java`、`OfficeRenderer.java`、`MathAndOfficeRegressionTest.java`。
- **Block 6（`block6-course-lecture`，2 个）**：`LectureScriptRepository.java`、`CourseLectureService.java`。
- **Block 7（`block7-realtime-qa`，3 个）**：`QaContextAssembler.java`、`StudentQaService.java`、`StudentQaHardeningTest.java`。
- **Block 8（`block8-adaptive-learning`，2 个）**：`LearnSessionRepository.java`、`LearningSessionQueryServiceImpl.java`。
- **Block 9 前端（`frontend/src`，14 个）**：`api/authContext.js`、`api/endpoints.js`、`api/http.js`、`App.vue`、`components/artifact/LessonCanvasView.vue`、`composables/useDebugSession.js`、`composables/useEventStream.js`、`student/api/studentApi.js`、`student/components/LecturePlayerBar.vue`、`student/components/RealtimeQaDrawer.vue`、`student/composables/useNarrationPlayer.js`、`student/composables/useStudentSession.js`、`student/kernel/narrationEngine.js`、`student/pages/StudentClassroomPage.vue`。

### 8.3 兼容性与架构影响说明

- **外部 REST 接口**：未破坏任何既有 URL、请求/响应 JSON 结构；`LessonController.downloadExport` 对纯 ASCII 文件名保持原 `Content-Disposition` 格式，仅非 ASCII/中文文件名按 RFC 5987 编码。
- **数据库迁移**：**无需任何 DDL/Schema 变更**，兼容第二轮前已有旧库数据。
- **新增依赖**：**0 个**（前后端均未新增任何 Maven 或 npm 依赖）。
- **九区块架构**：`ArchitectureGuardrailTest` 7/7 全部通过，无新增跨区块直接引用与循环依赖。

---

## 9. 未验证项目及真实限制

严格区分各类验证级别，避免任何模糊表述：

1. **已通过自动化实测（完整闭环）**：
   - R1、R2、R3、R4、P0-02、P0-03（Node Web Speech 状态机与全套 UI 映射）、P1-02、P1-03、P1-04、P1-05、P2-03、P2-05、P2-06（POI 结构/文本完整性/分页/形状坐标边界）、以及 7 项原有已关闭问题（含 P3-01 监听前拒启）。
   - 独立干净副本全量 `npm ci` / `npm test` / `npm run build` / `mvn test`，独立 JVM 冷重启 `persist` 持久化，6 组非法 `prod` 拒启与合法 `prod` 启动。
2. **已通过静态代码/配置核验**：
   - `docker-compose.yml` 与 `docs/sql/01_sys.sql`–`08_learn.sql` 18 张业务表前缀及实体字段一致性。
   - `.gitignore` 规则与 488 个交付文件零敏感信息核验。
3. **部分修复（无）**：
   - 本轮未遗留已知代码逻辑半成品。
4. **受环境限制未验证（需在具备对应环境的验收机补测）**：
   - **P1-01（Docker MySQL 8.0 真实容器部署）**：本机未安装 Docker，未执行真实 MySQL 8.0 空卷初始化、Hibernate `validate` 及容器重启持久化实跑。
   - **P2-06（Office/WPS/LibreOffice 视觉渲染人工核验）**：本机无 LibreOffice/WPS/Office CLI，未执行 PDF/图片视觉导出比对；已生成 `round3-sample-cover-overflow.pptx` 与 `round3-sample-cover-overflow.docx` 供人工打开检查。
   - **真实外部付费云服务连通性**：遵照授权纪律未调用真实付费 DeepSeek / 云端 ASR / 云端 TTS。
   - **真实桌面浏览器物理扬声器播放**：前端自动化基于模拟 `speechSynthesis` 事件验证，未在实体浏览器人工听音核验。
5. **待用户确认事项（尚未操作）**：
   - **P0-01（Git 候选提交）**：当前工作树已完成干净副本校验，但未执行 `git add` / `git commit` / `git push` / `git merge`，等待用户审阅确认后再决定是否生成候选提交。
