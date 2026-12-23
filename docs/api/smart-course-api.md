# Teacher-AI / A12 智能讲授与实时答疑开放接口文档

统一响应包装：`ApiResponse<T> { code, message, data, traceId, timestamp }`（`code = 0` 表示成功；SSE 与音频流接口分别返回 `text/event-stream` 与 `audio/mpeg` / `audio/wav`）。

## 通用身份与泛雅集成请求头

| 请求头 / 查询参数 | 适用范围 | 说明 |
|---|---|---|
| `X-Teacher-Id` / `?teacherId=` | 教师端 API | 教师身份标识（默认 `teacher-demo-01`） |
| `X-Role` / `?role=` | 全站 | 角色标识：`TEACHER` 或 `STUDENT`（`/api/student/**`、`/api/learning/**` 默认 `STUDENT`） |
| `X-Student-Id` / `?studentId=` | 学生端 API | 学生身份标识（默认 `student-demo-01`，严格用于多学生隔离） |
| `X-Fanya-User-Id` / `?fanyaUserId=` | 泛雅嵌入 | 泛雅平台用户 ID |
| `X-Fanya-Role` | 泛雅嵌入 | 泛雅平台角色（`TEACHER` / `STUDENT`） |
| `X-Fanya-Course-Id` / `?fanyaCourseId=` | 泛雅嵌入 | 泛雅课程 ID |
| `X-Fanya-Embed` / `?embed=fanya` | 泛雅嵌入 | 标记嵌入式运行态 |
| `X-Fanya-Timestamp`、`X-Fanya-Signature` | 泛雅生产验签 | 配置 `FANYA_SIGNING_SECRET` 后生效，对 `fanyaUserId\|role\|courseId\|timestamp` 做 HMAC-SHA256 |

---

## 一、TTS 语音合成接口（Block 1：`/api/tts`）

| 序号 | 方法与路径 | 说明 |
|---|---|---|
| 1 | `GET /api/tts/status` | 查询 TTS 供应商配置状态（`configured`、`provider`、`defaultVoice`、`availableVoices`、`browserFallbackSupported`、`statusMessage`） |
| 2 | `POST /api/tts/synthesize` | 分段语音合成，入参 `{ text, voice, speed, format }`，返回音频字节及响应头 `X-TTS-Provider`、`X-TTS-Cache: HIT\|MISS`、`X-TTS-Duration-Ms`；未配置时返回 `50301 TTS_UNAVAILABLE` |
| 3 | `POST /api/tts/preload` | 批量预加载后续讲授段落进入服务端磁盘缓存（单次上限 5 段） |

---

## 二、教师脚本管理与智课发布接口（Block 6：`/api/teacher`）

| 序号 | 方法与路径 | 说明 |
|---|---|---|
| 4 | `POST /api/teacher/projects/{projectId}/versions/{versionId}/scripts/generate` | 基于指定不可变课件版本及 Block 2 RAG 证据生成结构化讲授脚本 |
| 5 | `GET /api/teacher/projects/{projectId}/versions/{versionId}/scripts` | 获取指定版本全部讲授脚本列表 |
| 6 | `GET /api/teacher/scripts/{scriptId}` | 获取单个讲授脚本详情（含分段角色、逐句时长、关键代码行及验证引用） |
| 7 | `PUT /api/teacher/scripts/{scriptId}` | 教师编辑脚本并保存（`DRAFT` / `APPROVED`），服务端自动重新分句计算时长 |
| 8 | `POST /api/teacher/publications` | 锁定指定不可变版本 `versionId` 与 `scriptId` 发布智课（`allowCodeSandbox` 随学科自动计算） |
| 9 | `GET /api/teacher/projects/{projectId}/publications` | 查看项目全部历史发布记录 |
| 10 | `POST /api/teacher/publications/{publicationId}/archive` | 下线归档指定发布版本（不影响历史其他已发布版本） |

---

## 三、学生选课与智课内容接口（Block 6：`/api/student/courses`）

| 序号 | 方法与路径 | 说明 |
|---|---|---|
| 11 | `GET /api/student/courses?subject=&keyword=` | 浏览全部已发布（`PUBLISHED`）智课目录 |
| 12 | `GET /api/student/courses/{publicationId}` | 获取完整学习包（发布元信息、不可变 `LessonSnapshotDTO`、结构化 `LectureScriptDTO`、`TtsCapabilityDTO`） |
| 13 | `GET /api/student/courses/{publicationId}/script` | 单独获取已发布课程讲授脚本 |

---

## 四、学生实时打断与多轮答疑接口（Block 7：`/api/student/qa`）

| 序号 | 方法与路径 | 说明 |
|---|---|---|
| 14 | `POST /api/student/qa/ask` | 同步多轮上下文答疑；支持模式 `QUESTION` / `FOLLOW_UP` / `EXAMPLE` / `REPHRASE`；返回真实引用与 `evidenceInsufficient` 标记 |
| 15 | `POST /api/student/qa/ask/stream` | **SSE 流式答疑**（`text/event-stream`），依次推送 `qa_start`、`qa_citations`、`qa_delta`、`qa_done` / `qa_error` |
| 16 | `GET /api/student/qa/sessions/{learningSessionId}/turns?limit=20` | 查询当前学生在该会话中的多轮答疑记录（跨学生返回 `40300`） |
| 17 | `GET /api/student/qa/turns/{turnId}` | 查询当前学生单条答疑详情 |

---

## 五、自适应学习状态机与精准续接接口（Block 8：`/api/learning/sessions`）

| 序号 | 方法与路径 | 说明 |
|---|---|---|
| 18 | `POST /api/learning/sessions` | 启动或恢复学习会话（`{ publicationId, restart }`）；页面刷新重进自动返回原状态与书签 |
| 19 | `GET /api/learning/sessions?publicationId=` | 查询当前学生全部学习会话与进度（支持“继续上次学习”） |
| 20 | `GET /api/learning/sessions/{sessionId}` | 获取单个学习会话完整状态、当前书签、锁定锚点、补讲卡与掌握度 |
| 21 | `POST /api/learning/sessions/{sessionId}/playback` | 播放控制与进度上报（`PLAY`/`PAUSE`/`PROGRESS`/`SEEK`/`NEXT`/`PREV`/`REPLAY`/`COMPLETE_SEGMENT`，携带 `expectedStateVersion` 乐观锁） |
| 22 | `POST /api/learning/sessions/{sessionId}/interrupt` | 实时打断讲授，切换至 `ANSWERING` 并首次锁定原始 `resumeAnchor`（多轮追问不覆盖） |
| 23 | `POST /api/learning/sessions/{sessionId}/assess` | 理解度评估（`UNDERSTOOD`/`PARTIAL`/`NOT_UNDERSTOOD`/`CONTINUE`/`SKIP`），自适应流转至 `RESUMING` 或 `SUPPLEMENTING`（2 轮上限保护） |
| 24 | `POST /api/learning/sessions/{sessionId}/quiz-submit` | 提交补讲小测或课件内置 `EXERCISE` 练习，落库判分并刷新掌握度 |
| 25 | `POST /api/learning/sessions/{sessionId}/resume` | 精准续接原讲授位置（恢复 `resumeAnchor` 至 `currentBookmark`、生成自然过渡语 `resumeBridgeText`、转 `PLAYING`） |
| 26 | `GET /api/learning/sessions/{sessionId}/mastery` | 获取各知识点掌握状态与分数分布 |

---

## 六、超星泛雅平台标准化集成接口（Block 6：`/api/fanya`）

| 序号 | 方法与路径 | 说明 |
|---|---|---|
| 27 | `GET /api/fanya/courses` | 获取可嵌入泛雅平台的已发布智课清单 |
| 28 | `GET /api/fanya/courses/{publicationId}/embed-config` | 获取泛雅 iframe 嵌入地址（`/#/embed/fanya/{publicationId}`）、功能开关与当前参与方上下文 |
| 29 | `POST /api/fanya/courses/{publicationId}/script-async` | **异步任务集成接口**：创建 `sys_async_task` 并交由有界线程池异步刷新讲授脚本，立即返回 `taskId`（配合 `GET /api/tasks/{taskId}` 轮询或 SSE 订阅） |
| 30 | `GET /api/fanya/capabilities` | 获取 A12 开放接口清单与系统能力声明 |

> 配合 Block 1~5 原有项目、知识库异步解析（`POST /api/projects/{id}/materials`）、多轮备课、版本管理、多格式导出、代码沙箱及系统状态接口，系统通过 Swagger (`/swagger-ui.html`) 聚合暴露全部开放 API。

## 七、新增业务错误码

| 错误码 | HTTP 状态 | 含义 |
|---|---|---|
| `40007` | `400` | `INVALID_LEARNING_TRANSITION` — 非法学习状态机流转 |
| `40409` | `404` | `COURSE_NOT_PUBLISHED` — 课程未发布或已下线归档 |
| `40410` | `404` | `SCRIPT_NOT_FOUND` — 讲授脚本不存在 |
| `40411` | `404` | `LEARNING_SESSION_NOT_FOUND` — 学习会话不存在 |
| `40904` | `409` | `LEARNING_STATE_CONFLICT` — 学习状态版本冲突（防过期异步请求覆盖） |
| `50301` | `503` | `TTS_UNAVAILABLE` — 服务端 TTS 未配置或不可用（前端自动降级 Web Speech API） |
