# Teacher-AI 发布质量加固第二轮整改报告（独立 QA 审核闭环）

- **开发分支**：`feat/release-quality-hardening`
- **比较基线**：`origin/main` (`8aa07675d6fcd738a8485a8efed292e7ce13ca6d`)
- **独立审核依据**：`E:\workplace\teacher-review-8aa0767\review.md`（未修改审核报告及原始证据目录）
- **整改日期**：2026-12-25
- **Git 提交状态**：遵循约束，**未执行** `git commit`、`git push` 或合并至 `main`；全部有效工作树修改与新增源码均保留待用户确认后提交。

---

## 1. 总体整改结论

- **问题总数**：18 项（P0 阻塞 3 项、P1 高危 6 项、P2 中等 8 项、P3 建议 1 项）
- **已修复并通过自动化/本地实测验证**：**17 项**（P0-02、P0-03、P1-02、P1-03、P1-04、P1-05、P1-06、P2-01、P2-02、P2-03、P2-04、P2-05、P2-06、P2-07、P2-08、P3-01，以及 P0-01 干净副本构建与完整交付清单核验；注：P0-01 最终 git commit/push 待用户确认）
- **部分修复 / 依赖环境外部验收**：**1 项**（**P1-01**：已完成 `docker-compose.yml`、`.env.example`、`application-prod.yml` 与 `docs/deployment-and-env.md` 凭据统一、强口令必选与回环绑定改造，但本机无 Docker 环境，Docker MySQL 8.0 空卷初始化与 Hibernate `validate` 尚未实机运行）
- **未修复**：**0 项**
- **受环境/授权限制未实测项**：Docker Compose MySQL 8.0 实机初始化与重启、真实付费 DeepSeek/ASR/云端 TTS 线上连通性、真实浏览器可视化页面与物理扬声器播放、Office/WPS 视觉版面渲染（详见第 7 节）
- **复审建议**：**建议在用户按第 8 节清单确认提交快照后，进入独立 QA 第二轮复审**；在具备 Docker MySQL 8.0 与桌面浏览器的验收环境补跑 Compose 空卷初始化、Hibernate `validate` 与浏览器端到端冒烟即可满足正式发布放行条件。

---

## 2. 18 项问题逐项关闭矩阵

| 问题编号 | 严重级别 | 原问题 | 根因 | 修改文件及行号 | 修复方案 | 新增测试 | 实测结果 | 剩余风险 |
|---|---|---|---|---|---|---|---|---|
| **P0-01** | P0 阻塞 | 交付快照不完整（77 改 + 8 未跟踪均未纳入干净交付验证） | 新增类、Profile、Compose 与测试文件处于未跟踪状态，仅推当前 HEAD 等于原 main | `.gitignore`（核验无误排）、全量交付清单见第 8 节 | 核验全部既有 8 个及本轮新增 16 个未跟踪文件均为有效交付内容，无私密配置混入；导出 481 个有效工作树文件到独立干净副本执行 `mvn -B test-compile` | 独立干净副本 11 模块 `test-compile` + 非测试文件密钥扫描（0 命中） | **通过**：481 个交付文件在无 `.env` / `application-local.yml` / `target` / `storage` 下 11 模块全量编译通过 | 需用户确认后按第 8 节建议执行 `git add` / `git commit` |
| **P0-02** | P0 阻塞 | 生产开启 `require-auth-header` 后仍信任客户端裸头且前端自动回退演示 ID | `TeacherAuthInterceptor` 未对生产请求强制验签或网关鉴权；泛雅签名未绑定最终 `ActorContext`；前端无条件回退 `teacher-demo-01` / `student-demo-01` | `SignedAuthTokenCodec.java:1-155`、`InfraProperties.java:15-86`、`TeacherAuthInterceptor.java:1-315`、`ActorContextHolder.java:1-74`、`SystemController.java:113-146`、`application.yml:87-96`、`application-prod.yml:39-48`、`frontend/src/api/authContext.js:1-147`、`http.js:1-16`、`endpoints.js:1-29`、`studentApi.js:1-30`、`StudentCatalogPage.vue:3-105` | 引入明确 `authMode`（`demo`/`signed`/`trusted-gateway`）与 `allowDemoFallback`；生产默认 `signed`，强制验证 HMAC-SHA256 签名 Bearer 令牌（`v1.*`）或泛雅签名并严格绑定主体与角色，拒绝任何来源冲突与跨角色访问；SSE `?token=` / `?fanyaSignature=` 与 HTTP 同源校验；`trusted-gateway` 强制校验 `X-Gateway-Auth` 与可选 IP 白名单；前端生产构建默认关闭演示 ID 回退 | `TeacherAuthInterceptorTest`（5 项）、`narrationPlayback.test.js`（前端生产鉴权边界） | **通过**：缺失/伪造/过期/冲突身份均返回 401，跨角色返回 403，异步/异常清理线程上下文 | 外部校园网关/泛雅平台上线时需注入强随机 `AUTH_SIGNING_SECRET`/`FANYA_SIGNING_SECRET` 或按文档配置网关清头与内网隔离 |
| **P0-03** | P0 阻塞 | 无 `onstart` 时 `playing=true`，仅发 `onend` 被判正常完段并提交 `COMPLETE_SEGMENT` | `useNarrationPlayer.run()` 立即置 `playing=true`；未跟踪 `hasStarted` 与播放实例 `epoch`；状态徽章直接依赖服务端 `PLAYING` | `narrationEngine.js:56-103`、`useNarrationPlayer.js:1-395`、`useStudentSession.js:1-376`、`LecturePlayerBar.vue:1-69`、`StudentClassroomPage.vue:1-194` | 建立完整 7 态本地状态机（`IDLE`/`PREPARING`/`SPEAKING`/`PAUSED`/`BLOCKED`/`UNAVAILABLE`/`FINISHED`）；仅在当前 `playbackEpoch` 收到真实 `onstart` 或音频 `onplaying` 后才进入 `SPEAKING`（`playing=true`）；无启动的 `onend`、超时或取消均返回 `false` 并保留最后有效书签，绝不触发 `COMPLETE_SEGMENT`；讲授与答疑 `sourceKind` 互斥；暂停同步失败仍保持本地暂停态；前端徽章改用 `describeEffectivePlaybackState` | `frontend/test/narrationPlayback.test.js`（10 项：无 start、先 end、正常播完、初始化超时、取消与迟到事件、讲授/答疑互斥、不支持降级、暂停同步失败、快速切段） | **通过**：10/10 新增测试通过，复现探针已彻底关闭 | 真实桌面浏览器物理发声与系统语音包延迟需在有声桌面环境人工复测 |
| **P1-01** | P1 高危 | Compose 默认口令与部署文档不一致，含公开固定密码与全接口映射 | `docker-compose.yml` 硬编码回退口令，文档示例密码不匹配，端口默认 `0.0.0.0:3306` | `docker-compose.yml:1-28`、`.env.example:1-66`、`docs/deployment-and-env.md:1-147` | 移除全部公开默认密码，改用 Compose 必填校验语法 `${MYSQL_ROOT_PASSWORD:?...}` 与 `${SPRING_DATASOURCE_PASSWORD:?...}`；前后端统一变量名；默认绑定 `127.0.0.1` 回环地址；文档补充 `.env` 与进程环境变量区别、空卷初始化 vs 旧卷改密、Windows PowerShell 完整步骤 | 静态配置一致性核对 + `persist` Profile 启停跨重启实测 + `prod` Profile 拒启实测 | **部分验证**：静态配置与 `persist`/`prod` 实测通过；本机未安装 Docker，未执行 `docker compose config`/`up` | 需在具备 Docker 的机器执行空卷建表、Hibernate `validate` 与重启验收 |
| **P1-02** | P1 高危 | 曾发布脚本被新脚本替换或归档后仍可被原地修改，仅改标题/状态不派生草稿 | `CourseLectureService.updateScript` 仅检查当前 `PUBLISHED` 活跃引用且仅限 `req.segments() != null` | `LectureScriptDTO.java:6-48`、`LecturePublicationRepository.java:20-21`、`CourseLectureService.java:49-364` | 发布激活 `activate()` 时永久将脚本标记为 `PUBLISHED`；`updateScript` 对任何状态为 `PUBLISHED` 或被发布引用的脚本（含已替换/已归档）无论改标题、状态还是段落一律派生全新 `DRAFT` 并保留 `sourceScriptId`，不替换活跃发布；对同 `(projectId, versionId)` 的编辑/发布/刷新加分段锁 | `ScriptImmutabilityAndDurationTest`、`DeliveryAcceptanceIntegrationTest.scenarioE` | **通过**：发布 A → 建会话 → 发 B → 改 A 标题/状态/段落 → 归档/恢复旧版后，脚本 A 与学生历史会话完全不变 | 无新增已知风险 |
| **P1-03** | P1 高危 | 首次答疑未校验学习会话存在性、归属与版本，未消费 `expectedStateVersion` | Block 7 仅检查已有 `QaConversationEntity`，缺乏对 Block 8 学习会话的只读校验契约 | `LearningSessionQueryService.java:1-29`、`LearningSessionQueryServiceImpl.java:1-64`、`StudentQaService.java:118-206, 405-415` | 在 `common-contract` 新增只读 `LearningSessionQueryService`，Block 8 提供独立实现类（仅依赖 `LearnSessionRepository`，避免与 Block 7 循环依赖）；`StudentQaService` 在 `prepare` 与落库事务内双重校验会话存在、学生归属、发布/版本/锚点一致及 `expectedStateVersion` | `StudentQaHardeningTest`（首轮缺失/跨学生/过期版本/错锚点/并发首轮）、`DeliveryAcceptanceIntegrationTest.scenarioE` | **通过**：缺失 404、跨学生 403、版本/锚点冲突 409、并发首轮仅建 1 条会话 | 无新增已知风险 |
| **P1-04** | P1 高危 | SSE 断连/超时后上游模型流继续运行并可能持久化，且无增量时伪造 TTFT | `ModelAdapterClient.streamChat` 无取消信号；`StudentQaService` 未中断上游读流且无增量时以 `totalMs` 替代 `ttftMs` | `ModelAdapterClient.java:35-56`、`OpenAiCompatibleModelAdapterClient.java:177-370`、`StudentQaService.java:225-402` | 新增向后兼容的 3 参数 `streamChat(req, onDelta, cancelled)`；`OpenAiCompatibleModelAdapterClient` 改用 `sendAsync` + 可取消轮询关闭 `InputStream` 与中断读任务；`StudentQaService` 传播取消并中断工作线程，落库事务前复核取消态，防重复 `complete()`；仅观测到真实非空增量时记录 TTFT，否则为 `null` | `ModelNetworkAndAsrTest`（流取消传播）、`StudentQaHardeningTest`（首字前超时取消、断连不落库、取消后立即可再提问、无增量 TTFT=null） | **通过**：取消在 <1s 内中止上游读取且 0 脏记录落库 | 真实反向代理断流行为需在线上网关环境复测 |
| **P1-05** | P1 高危 | 在途重复上传产生永远停留在 RUNNING 30% 的悬空任务，并发首传无去重占位 | `MaterialService` 对在途重复文件新建未投递 Worker 的任务；检查与插入间无并发锁 | `MaterialParseWorker.java:54-105, 200-204`、`MaterialService.java:57-125, 239-256` | 按 `(projectId, sha256)` 分段加锁串行化入库与在途占位；在 `MaterialParseWorker` 维护 `activeTasksByMaterialId`，在途重复上传直接复用真实原 `taskId`（遗留孤儿 PENDING/PARSING 则补发真实解析任务），`finally` 释放映射，确保所有返回 `taskId` 必然到达终态 | `DeliveryAcceptanceIntegrationTest.scenarioD`（串行重复 + 3 线程并发重复 + 全部 `taskId` 终态校验 + 跨项目隔离） | **通过**：并发 3 次上传仅建 1 份资料，所有返回 `taskId` 全部达到 `SUCCEEDED` | 多实例水平扩展时建议将内存锁升级为分布式锁或数据库唯一条件约束 |
| **P1-06** | P1 高危 | 沙箱按用户并发配额检查与创建非原子；发布查询服务缺失时学生直接放行 | `sessions.values().stream().count()` 存在 TOCTOU 竞态；`if (query != null && !...)` 缺失即放行 | `PythonSandboxController.java:1-278`、`PythonWorker.java:118-145`、`PersistentLessonService.java:68-76` | 使用 `ConcurrentHashMap<Owner, AtomicInteger>` 原子预占/归还每用户配额（上限 3）+ 全局信号量（上限 10），配合 `AtomicBoolean quotaReleased` 防重复归还；学生请求在 `PublishedCourseQueryService` 缺失时 Fail-Closed 返回 403；撤回发布后存量学生会话在下次指令/订阅时自动销毁并归还配额；`PythonWorker.close()` 级联强杀子孙进程；`PersistentLessonService.getCodeBlock` 补充项目归属校验 | `PythonSandboxHardeningTest`（缺服务拒放、AST 失败归还配额、6 并发严格限 3、撤回发布自动终止存量会话、重复关闭不超发许可） | **通过**：Block 5 全部 30 项测试通过 | 生产容器部署仍建议配合非 root 用户与 cgroup 资源限制 |
| **P2-01** | P2 中等 | 嵌套分数 `\frac{1}{\sqrt{2}}` 导出与朗读错误；`\rightarrow` 变 `arrow`；`!=` 读 `!等于`；前端希腊字母丢失 | 无边界字符串替换与不支持嵌套括号的 `[^{}]+?` 正则，且操作符顺序错误 | `LatexMathParser.java:1-519`、`SpeechTextNormalizer.java:1-106`、`MathFormatHelper.java:1-31`、`frontend/src/utils/markdown.js:343-618` | 在 `common-contract` 实现共享递归平衡括号 LaTeX 分词与渲染引擎（HTML/Unicode/中文朗读同源），前端镜像同等递归解析器；完整命令分词、最长多字符运算符优先、保护行内代码/日期/路径/货币 | `MathAndOfficeRegressionTest`、`frontend/test/markdownMath.test.js`（全 16+ 必测表达式及代码/日期保护） | **通过**：双端朗读与 HTML/Office 导出语义完全一致 | 极少数冷门宏包命令采用保留命令名安全降级 |
| **P2-02** | P2 中等 | 表格 `$|x|$` 错误拆列；链接 URL 中 `$x$` 被替换为 HTML 破坏 `href` | 表格直接 `split('|')`；行内先抽公式再解析链接 | `frontend/src/utils/markdown.js:21-285`、`MarkdownRenderer.java:259-456`、`MarkdownBlockParser.java:240-467` | 前后端统一升级为语法感知表格拆列（忽略 `\|`、行内代码、数学公式内竖线）；行内解析严格按「行内代码 → 链接（URL 原样转义不进公式，仅可见标签渲染公式）→ 数学公式」顺序；保留 `trust:false`、HTML 转义与货币区分 | `frontend/test/markdownMath.test.js`、`MathAndOfficeRegressionTest`（DOM 属性断言、列数断言、XSS/协议回归） | **通过**：`$ |x|$` 保持 2 列，`href` 完整无标签注入 | 无新增已知风险 |
| **P2-03** | P2 中等 | 流式 `readLine` 的 `IOException` 被 `ExecutionException` 包装后误映射 502，上游响应体片段可能泄露 | 未递归解包 `ExecutionException`/`CompletionException`；异常消息拼接原始上游 `responseBody` | `OpenAiCompatibleModelAdapterClient.java:320-360, 710-740, 1030-1055` | 新增 `classifyStreamFailure` 递归展开包装异常，统一映射 429/504/503/502；上游 401/403 固定映射 502（绝不误判本地登录态失效）；抑制原始上游响应体进入用户可见错误消息；内部 `response_format` 400 降级改查 `HttpStatusCodeException` 原因链 | `ModelNetworkAndAsrTest`（流中途断流→503、超时→504、429→429 无密钥泄露、上游 401→502） | **通过**：同步与流式网络异常分类完全统一 | 无新增已知风险 |
| **P2-04** | P2 中等 | 非本地 ASR 仅填 URL 无 Key 时 `/api/audio/status` 误报可用，实际调用被拒 | `AudioTranscribeService.getCapability()` 与 `OpenAiCompatibleModelAdapterClient.transcribeAudio()` 各写一套判定 | `AsrConfigResolver.java:1-69`、`AudioTranscribeService.java:43-68`、`OpenAiCompatibleModelAdapterClient.java:582-648` | 抽取共享 `AsrConfigResolver`，统一区分 `mock`/`disabled`/`unconfigured`/`configured`，非本地端点缺 `ASR_API_KEY` 时能力查询与调用一致返回不可用，保留本地 `127.0.0.1`/`localhost` 免密例外，与 DeepSeek 对话密钥完全独立 | `ModelNetworkAndAsrTest.asrCapabilityAndInvocationShareSingleSourceOfTruth` | **通过**：非本地无 Key 报 `unconfigured` 且调用抛 `ASR_UNAVAILABLE`；本地免密与 `disabled` 准确区分 | 无新增已知风险 |
| **P2-05** | P2 中等 | “查找文章中心句”“数字从小到大排序”等非编程课误命中编程关键词 | `IntentRules.PROGRAMMING` 含裸词“查找”“排序”“程序” | `IntentRules.java:25-95, 155-205` | 区分显式编程语言/算法/代码调试词、显式否定（“不需要编程”）与学科语境；裸词“查找/排序/程序”不再触发 `needCodeDemo=true`；保留跨学科显式 Python 请求（如“使用 Python 可视化数学函数”）与多轮主动开关能力；冻结前复核一致性 | `IntentClassificationRegressionTest`（全部 8 组必测样例）+ 原有 `IntentRulesTest`、`LessonRuntimeIntegrationTest` | **通过**：非编程课均 `false`，编程与跨学科 Python 课均 `true` | 无新增已知风险 |
| **P2-06** | P2 中等 | PPTX 超长表头、首行与单格可能裁切溢出页面；长封面标题可能遮挡目标 | `estimatePptxRowHeight` 封顶 220pt 且首行不检查剩余高度；封面标题框固定 92px | `OfficeRenderer.java:582-645, 801-955` | 移除 220pt 假封顶，按真实可用高度将超长表头与超长单元格拆分为续行/续页并每页重复表头；封面按标题实际显示宽度自适应高度并将溢出学习目标分页至“学习目标（续）” | `MathAndOfficeRegressionTest.pptxAndDocxHandleOversizedTableCellsLongCoverAndLongCodeWithoutCorruption` | **通过**：POI 重新打开校验通过，表格拆页重复表头且锚框不越界，长代码与嵌套公式完整保留 | 本机无 LibreOffice/WPS，视觉排版未人工目视检查 |
| **P2-07** | P2 中等 | 方程类课程连续两轮模型异常时降级补讲重复同一内容 | `UnderstandingAssessmentEngine.fallbackLesson` 的方程分支遗漏 `round > 1` 差异化策略，且缺最终去重兜底 | `UnderstandingAssessmentEngine.java:94-118, 184-210` | 为方程/代数分支补充 Round 1（天平类比）、Round 2（逆运算倒带法 + 移项小测）、Round 3+（错因对比诊断）不同策略，并增加最终与 `previousExplanation` 重复检测兜底切换策略；保留最大轮次护栏与原始书签 | `SupplementVariationRegressionTest` | **通过**：连续 2 轮模型失败生成完全不同的解释、例题、前置知识与小测，第 3 轮触发 `FORCE_CONTINUE_GUARD` | 无新增已知风险 |
| **P2-08** | P2 中等 | 45 分钟课程实际估算讲授 50 分钟时，仅把建议讲授截断为 42 分钟而不提示超时 | `TimeAllocationDTO` 缺少实际估算与超时预警字段，`buildTimeAllocation` 直接截断 | `LectureScriptDTO.java:58-76`、`LectureScriptGenerator.java:94-155` | 扩展 `TimeAllocationDTO`（保留旧 6 参构造器向后兼容），明确输出 `actualNarrationSeconds`、`actualNarrationMinutes`、`overtime`、`overtimeMinutes`、`adjustmentAdvice`；建议 4 项分配总和严格等于目标课时，超时如实预警并给调整建议，绝不自动删减教学内容；编辑脚本后自动重算 | `ScriptImmutabilityAndDurationTest.durationCalibrationSupports30_40_45_60MinutesAndExplicitlyReports50MinOvertime` | **通过**：30/40/45/60 分钟四项和准确，50 分钟超长讲稿如实标志 `overtime=true` 与 5 分钟超时差 | 无新增已知风险 |
| **P3-01** | P3 建议 | `StartupConfigValidator` 摘要过度承诺，未覆盖预留 `block4-code` 且未区分凭据配置与连通性 | 仅判 `apiKey` 非空和 URL 含 `:mem:`，未校验弱占位符、认证模式与预留开关 | `StartupConfigValidator.java:1-190` | 覆盖全部生效 Mock 及预留 `block4-code`；检查占位符密钥、生产认证模式与 ≥16 位强密钥；结合 `DataSource` 元信息识别数据库引擎类型；摘要显式区分 `aiCredentialsConfigured` 与 `aiConnectivityVerified=false`，严禁日志输出密钥 | `TeacherAuthInterceptorTest.startupConfigValidatorEnforcesProdAuthMockFlagsAndDatasourceRules` + `prod` Profile 实机启动拒启测试 | **通过**：非法 `prod` 启动立即以退出码 1 拒绝并列出全部精确原因，`persist` 正常启动 | 无新增已知风险 |

---

## 3. 九区块整改矩阵

| 区块 | 状态 | 说明与实测边界 |
|---|---|---|
| Block 1 基建与 AI 中台 | **已通过**（本地自动化 + `persist`/`prod` 实测） | 22/22 项单测通过；生产签名令牌/泛雅绑定/网关鉴权、流式取消与异常统一映射、ASR 单一真源、启动自检器均已闭合；真实 DeepSeek/云端 ASR/Docker MySQL 8.0 待外部环境实测 |
| Block 2 知识库与 RAG | **已通过** | 27/27 项单测 + 交付集成并发上传测试通过；重复上传复用真实在途 `taskId`，0 悬空任务，组合形状 PPTX 与跨项目隔离正常 |
| Block 3 教学编排 | **已通过** | 63/63 项单测通过；8 组学科语境与模糊词回归全通过，保留多轮 `needCodeDemo` 切换与代码沙箱兼容预检 |
| Block 4 课件与导出 | **已通过**（自动化结构校验；视觉待 Office/WPS 复核） | 53/53 项单测通过；递归 LaTeX 解析器、表格 `$|x|$` 与链接 `href` 保护、PPTX 超长单元格/表头/封面分页全部闭合 |
| Block 5 Python 沙箱 | **已通过** | 30/30 项单测通过；原子用户/全局配额、无重复释放、发布查询服务缺失 Fail-Closed、撤回发布自动终止存量会话、子进程树强杀均已验证 |
| Block 6 课程发布与讲授脚本 | **已通过** | 8/8 项单测 + 端到端场景 E 通过；曾发布脚本永久不可变（含替换/归档/仅改标题状态），课时分配与实际讲授超时校准闭合 |
| Block 7 学生实时答疑 | **已通过** | 10/10 项单测 + 端到端场景 E 通过；首次答疑强制绑定学习会话归属/版本/锚点/`expectedStateVersion`；SSE 取消传播至上游且不落库；TTFT 如实记录 |
| Block 8 智能学习续接 | **已通过** | 3/3 项单测 + 端到端集成通过；新增独立 `LearningSessionQueryServiceImpl` 无循环依赖；方程类两轮模型失败补讲完全差异化 |
| Block 9 双端前端 | **已通过**（单测 + 构建；真机浏览器待目视验收） | 30/30 项单测 + `vite build` 成功；7 态诚实语音播放器、讲授/答疑互斥、暂停同步失败保真、Markdown 表格与链接隔离、生产禁用演示回退均已闭合 |

---

## 4. 架构及兼容性说明

1. **新增/变更的 `common-contract`（全部保持向后兼容）**：
   - 新增 `com.teacherai.contract.learning.LearningSessionQueryService`（只读查询接口与 `LearningSessionSnapshotDTO`，由 Block 8 独立 Bean `LearningSessionQueryServiceImpl` 实现，无任何跨表访问或循环依赖；`ArchitectureGuardrailTest` 7/7 通过）。
   - 新增 `com.teacherai.contract.common.LatexMathParser`（共享无状态递归 LaTeX 解析器，消除 Block 4 与 `SpeechTextNormalizer` 重复逻辑）。
   - `ModelAdapterClient`：新增带 `default` 实现的 3 参数重载 `streamChat(ChatRequest, Consumer<String>, BooleanSupplier)`，完全兼容旧实现与旧调用方。
   - `LectureScriptDTO`：新增可选尾部字段 `sourceScriptId`；`TimeAllocationDTO` 新增 `actualNarrationSeconds`、`actualNarrationMinutes`、`overtime`、`overtimeMinutes`、`adjustmentAdvice`，均保留原有全部旧构造器。
   - `AudioTranscribeService.AsrCapabilityDTO`：新增尾部字段 `state`，保留旧 5 参构造器。
2. **数据库结构变化与迁移**：
   - **无需数据库 Schema 变更或存量迁移**；全部 18 张表结构、前缀隔离（`sys_` / `kb_` / `chat_` / `lesson_` / `sandbox_` / `lecture_` / `qa_` / `learn_`）保持不变。
   - `LectureScriptDTO` 与 `TimeAllocationDTO` 新字段通过 `script_json` JSON 序列化存储，Jackson 自动兼容读取历史无新字段 JSON。

---

## 5. 安全专项结论

- **身份认证与角色授权**：生产模式（`prod` Profile / `require-auth-header=true`）强制验证 HMAC-SHA256 签名令牌、泛雅签名或可信网关共享密钥，禁止裸客户端头与默认演示账号回退；任何多来源身份或角色冲突均返回 401；教师/学生端点严格隔离（跨角色返回 403）。
- **跨用户归属隔离**：覆盖项目、资料、课件、模型日志（按本人项目过滤）、讲授脚本、学习会话、首次及多轮答疑（强制绑定学习会话主体与 `expectedStateVersion`）、代码沙箱会话（教师读取代码块也校验项目归属）。
- **XSS 与 Markdown 安全**：HTML 转义、KaTeX `trust:false`、仅允许 `http(s)://` 链接、URL 与代码节点完全免于数学 HTML 注入，已通过脚本标签、事件属性、`javascript:` 协议与 `\href` 回归。
- **Python 沙箱防护**：保留原有 `SandboxLimitError(BaseException)`、AST 白名单、受限内置函数、环境变量清理、4 秒超时与内存/输出上限，新增原子用户/全局配额、发布服务缺失 Fail-Closed、撤回发布终止存量会话与子孙进程强杀。
- **密钥保护与敏感日志**：全量变更与新增非测试文件密钥扫描 0 命中；`StartupConfigValidator` 与模型客户端均禁止打印密钥及原始上游响应正文，上游 401/403 固定映射为 502（不误判本地认证失效）。

---

## 6. 自动化测试与部署验证真实结果

### 6.1 后端全量测试
- **执行命令**：`mvn -f backend/pom.xml -B test`
- **结果**：**BUILD SUCCESS**（总耗时 01:41 min）
- **总计**：**240 项通过（基线 218 + 本轮新增 22 项回归测试），0 失败，0 错误，0 跳过**
- **分模块明细**：
  - `common-contract`：编译通过（0 单测，由各业务模块覆盖）
  - `block1-infra-ai`：22 通过（+7：`TeacherAuthInterceptorTest` 5、`ModelNetworkAndAsrTest` 2）
  - `block2-knowledge-rag`：27 通过
  - `block3-orchestration`：63 通过（+2：`IntentClassificationRegressionTest` 2）
  - `block4-lesson-export`：53 通过（+3：`MathAndOfficeRegressionTest` 3）
  - `block5-code-sandbox`：30 通过（+2：`PythonSandboxHardeningTest` 2）
  - `block6-course-lecture`：8 通过（+2：`ScriptImmutabilityAndDurationTest` 2）
  - `block7-realtime-qa`：10 通过（+4：`StudentQaHardeningTest` 4）
  - `block8-adaptive-learning`：3 通过（+1：`SupplementVariationRegressionTest` 1）
  - `app-bootstrap`：24 通过（+1：`DeliveryAcceptanceIntegrationTest.scenarioE`，同时扩展 `scenarioD` 并发与任务终态断言）

### 6.2 后端打包与 P0-01 干净副本编译
- **执行命令**：`mvn -f backend/pom.xml -B package -DskipTests` -> **BUILD SUCCESS**
- **干净副本验证**：导出全部 481 个已跟踪 + 非忽略未跟踪交付文件至隔离目录（不含 `.env`、`application-local.yml`、`target/`、`storage/`），执行 `mvn -B test-compile` -> **11 模块全部通过**。

### 6.3 前端单测与生产构建
- **执行命令**：`cd frontend && npm test && npm run build`
- **测试结果**：**30 通过（基线 18 + 新增 12 项），0 失败，0 跳过**
- **构建结果**：`vite build` 成功（803ms，产出 `frontend/dist/`）

### 6.4 本地部署与 Profile 实测
- **`persist` Profile 启停与跨重启数据保留**：
  - 使用独立临时 H2 文件库与 `TTS_PROVIDER=disabled` 启动 `app-bootstrap-0.0.1-SNAPSHOT.jar`；
  - `GET /api/system/health` 返回 HTTP 200（`status=UP`，`database.detail="H2 (persistent)"`，`storage.writable=true`）；
  - `POST /api/projects` 创建 `proj-708b2ee8de43`，生成 `teacherai.mv.db`；
  - 终止进程后重启，再次查询 `GET /api/projects` 确认 `proj-708b2ee8de43` 完整保留。
- **`prod` Profile 拒启实测**：
  - 传入内存库、开启 Mock、启用演示种子与 `auth-mode=demo` 启动 `prod` Profile，进程以退出码 `1` 立即拒绝启动，并清晰打印全部 4 项违规原因。

---

## 7. 未验证项目（受环境与授权限制，均未标记为已通过）

1. **Docker Compose 与 MySQL 8.0 实机部署**：本机未安装 Docker（`docker` 命令不可用），`docker compose config --quiet`、空卷自动执行 `01_sys.sql` ~ `08_learn.sql`、MySQL 8.0 下 Hibernate `ddl-auto=validate` 与容器重启留数均**未实测**。
2. **真实外部付费大模型与语音网关**：按约束未消耗真实付费模型额度，未实测 DeepSeek 线上真实生成、真实外接 ASR 或云端 TTS 连通性。
3. **真实桌面浏览器交互与物理音频输出**：前端播放状态机与竞态通过 Node 自动化模拟 Web Speech 实测，但未在真实 Chrome/Edge 桌面环境中人工验证控制台、物理扬声器发声、`voiceschanged` 真机冷启动时序及页面刷新恢复杂项。
4. **Office / WPS / LibreOffice 视觉渲染**：本机未安装 LibreOffice (`soffice`) 或 WPS CLI，DOCX/PPTX 已通过 Apache POI 重新解析校验结构、列数、锚框与完整内容，但**未人工目视检查**视觉排版。

---

## 8. Git 交付清单（待用户确认后提交，严禁直接合并至 `main`）

### 8.1 已跟踪修改文件（85 个）
见 `git diff --stat origin/main`（保留第一轮全部 77 个有效修改，叠加本轮安全/播放/并发/公式/分页/时长整改，共 85 个已跟踪文件修改，`git diff --check` 零告警）。

### 8.2 必须纳入提交的新增/未跟踪文件（共 25 个，含本报告）
- **部署与 Profile 配置（3 个）**：
  - `docker-compose.yml`
  - `backend/app-bootstrap/src/main/resources/application-persist.yml`
  - `backend/app-bootstrap/src/main/resources/application-prod.yml`
- **后端新增核心源码（8 个）**：
  - `backend/common-contract/src/main/java/com/teacherai/contract/common/LatexMathParser.java`
  - `backend/common-contract/src/main/java/com/teacherai/contract/common/SpeechTextNormalizer.java`
  - `backend/common-contract/src/main/java/com/teacherai/contract/learning/LearningSessionQueryService.java`
  - `backend/block1-infra-ai/src/main/java/com/teacherai/block1/ai/AsrConfigResolver.java`
  - `backend/block1-infra-ai/src/main/java/com/teacherai/block1/system/StartupConfigValidator.java`
  - `backend/block1-infra-ai/src/main/java/com/teacherai/block1/web/SignedAuthTokenCodec.java`
  - `backend/block4-lesson-export/src/main/java/com/teacherai/block4/render/MathFormatHelper.java`
  - `backend/block8-adaptive-learning/src/main/java/com/teacherai/block8/service/LearningSessionQueryServiceImpl.java`
- **前端新增核心源码（1 个）**：
  - `frontend/src/api/authContext.js`
- **新增自动化测试（12 个）**：
  - `backend/app-bootstrap/src/test/java/com/teacherai/DeliveryAcceptanceIntegrationTest.java`
  - `backend/block1-infra-ai/src/test/java/com/teacherai/block1/ai/ModelNetworkAndAsrTest.java`
  - `backend/block1-infra-ai/src/test/java/com/teacherai/block1/web/TeacherAuthInterceptorTest.java`
  - `backend/block3-orchestration/src/test/java/com/teacherai/block3/service/IntentClassificationRegressionTest.java`
  - `backend/block4-lesson-export/src/test/java/com/teacherai/block4/render/MathAndOfficeRegressionTest.java`
  - `backend/block4-lesson-export/src/test/java/com/teacherai/block4/service/OfficeExportTestBridge.java`
  - `backend/block5-code-sandbox/src/test/java/com/teacherai/block5/controller/PythonSandboxHardeningTest.java`
  - `backend/block6-course-lecture/src/test/java/com/teacherai/block6/ScriptImmutabilityAndDurationTest.java`
  - `backend/block7-realtime-qa/src/test/java/com/teacherai/block7/StudentQaHardeningTest.java`
  - `backend/block8-adaptive-learning/src/test/java/com/teacherai/block8/SupplementVariationRegressionTest.java`
  - `frontend/test/markdownMath.test.js`
  - `frontend/test/narrationPlayback.test.js`
- **整改报告（1 个）**：
  - `docs/reports/release-quality-hardening-round2.md`

### 8.3 必须排除（已在 `.gitignore` 忽略，严禁强制纳入）
- `.env`、`.env.*`（除 `.env.example`）、`**/application-local.yml`、`frontend/.env.local`
- `backend/*/target/`、`backend/storage/`、`frontend/dist/`、`frontend/node_modules/`、`eval/a12-benchmark/corpus/`

### 8.4 建议提交拆分（用户确认后在 `feat/release-quality-hardening` 分支执行）
1. `feat(auth,deploy): 加固生产签名/网关认证边界、启动自检器与 Docker/Profile 部署配置`（Block 1 认证/自检/异常/ASR + `docker-compose.yml` + `application-*.yml` + `.env.example` + `docs/deployment-and-env.md` + `frontend/src/api/authContext.js` 等）
2. `fix(student-player,markdown): 修复前端语音状态机防伪播竞态与 Markdown/LaTeX 上下文解析`（Block 9 播放器/会话 + 共享 `LatexMathParser` / `SpeechTextNormalizer` / `MathFormatHelper` / `markdown.js`）
3. `fix(blocks2-8): 修复知识库并发任务、脚本永久不可变、QA 会话绑定与取消、沙箱配额、分类与 Office 分页`（Block 2/3/4/5/6/7/8 核心修复及对应单测/集成测试）
4. `docs(qa): 补充第二轮发布质量加固整改报告`（`docs/reports/release-quality-hardening-round2.md`）
