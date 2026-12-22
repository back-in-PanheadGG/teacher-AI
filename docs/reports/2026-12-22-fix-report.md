# Teacher-AI Bug 修复与动态代码区块功能完善报告

- **日期**：2026-12-22
- **项目目录**：`E:\workplace\teacher-AI`
- **基线分支**：`main`（已完整保留既有未提交修改：`MockLessonVersionService.java`、`MockLessonControllerTest.java`、`MockLessonVersionServiceTest.java`、`.acceptance/`、`frontend/e2e/`，未执行提交/推送/覆盖）
- **真实验证环境**：前端 `http://127.0.0.1:15176/` + 后端 `http://127.0.0.1:18084/`（全部 6 项 Mock 开关关闭，接入 DeepSeek 官方 API `deepseek-flash` + 本地 256 维确定性向量引擎 + 受限 CPython 3.11.9 沙箱）

---

## 一、P1–P3 缺陷根因确认与修复方案

### B1（P1）：知识库解析失败（HTTP 404 `/embeddings`）

- **确认根因**：
  - `OpenAiCompatibleModelAdapterClient.embed()` 复用了聊天模型的 `RestClient`（`app.ai.base-url=https://api.deepseek.com/v1`）与凭证，携带 OpenAI 默认模型 `text-embedding-3-small` 请求 `POST https://api.deepseek.com/v1/embeddings`。DeepSeek 官方 API 不提供 `/embeddings` 端点，返回 HTTP 404，导致 `MaterialParseWorker` 置 `FAILED`、0 切片，进而阻断 RAG 检索与真实引用溯源。
  - 既有 `VectorIndexService.cosineSimilarity()` 对不同维度向量直接按 `Math.min(a.length, b.length)` 计算截断内积，存在跨模型/旧索引隐式错算风险；同时缺少对失败/旧索引资料的重新索引入口与显式关键词降级检索通道。
- **实际修复**：
  1. **聊天与向量客户端/配置彻底解耦**（Block 1）：
     - 在 [AiProperties.java](file:///E:/workplace/teacher-AI/backend/block1-infra-ai/src/main/java/com/teacherai/block1/ai/AiProperties.java) 与 [application.yml](file:///E:/workplace/teacher-AI/backend/app-bootstrap/src/main/resources/application.yml) 新增独立 `app.ai.embedding.*` 配置块（`provider` / `base-url` / `api-key` / `model` / `local-dimension` / 独立超时）。
     - 新增 [LocalTextEmbeddingEngine.java](file:///E:/workplace/teacher-AI/backend/block1-infra-ai/src/main/java/com/teacherai/block1/ai/LocalTextEmbeddingEngine.java)：真实、确定性、零外部付费依赖的本地双语特征向量引擎（`local-bilingual-ngram-256`，提取汉字 1/2/3-gram、英文词干与子词/字符 3-gram、常见算法符号，次线性词频加权 `1 + ln(tf)` + SHA-256 符号哈希双投影 + L2 归一化；文档与查询使用同一引擎与 256 维向量空间，非随机/伪造向量）。
     - 在 [OpenAiCompatibleModelAdapterClient.java](file:///E:/workplace/teacher-AI/backend/block1-infra-ai/src/main/java/com/teacherai/block1/ai/OpenAiCompatibleModelAdapterClient.java) 分离 `chatRestClient` 与 `embeddingRestClient`：`auto` 模式下仅当显式配置 `app.ai.embedding.base-url` 时调用独立外部 OpenAI 兼容向量服务，否则使用 `LocalTextEmbeddingEngine`；配置错误或服务不可用时给出指向 Embedding 服务的明确错误提示。
  2. **旧索引兼容、重索引重试与可识别关键词降级**（Block 2 + 前端）：
     - [VectorIndexService.java](file:///E:/workplace/teacher-AI/backend/block2-knowledge-rag/src/main/java/com/teacherai/block2/index/VectorIndexService.java)：新增 `isDimensionCompatible()` 拒绝跨维度截断内积；支持加载空向量切片；新增 `buildKeywordOnlyIndex()`。
     - [KnowledgeRetrievalServiceImpl.java](file:///E:/workplace/teacher-AI/backend/block2-knowledge-rag/src/main/java/com/teacherai/block2/service/KnowledgeRetrievalServiceImpl.java)：查询向量化失败或检测到旧索引维度不兼容时，记录明确告警 `[RAG_DEGRADED_KEYWORD_FALLBACK]` / `[RAG_INDEX_DIMENSION_MISMATCH]` 并安全降级为关键词通道检索。
     - [MaterialService.java](file:///E:/workplace/teacher-AI/backend/block2-knowledge-rag/src/main/java/com/teacherai/block2/service/MaterialService.java)、[MaterialController.java](file:///E:/workplace/teacher-AI/backend/block2-knowledge-rag/src/main/java/com/teacherai/block2/controller/MaterialController.java)、[KnowledgeBaseView.vue](file:///E:/workplace/teacher-AI/frontend/src/components/artifact/KnowledgeBaseView.vue)：新增 `POST /api/materials/{materialId}/reindex` 与前端「重试 / 重索引」操作，支持基于落盘原件一键恢复失败资料或重建向量索引。
     - [MaterialParseWorker.java](file:///E:/workplace/teacher-AI/backend/block2-knowledge-rag/src/main/java/com/teacherai/block2/worker/MaterialParseWorker.java) + [KnowledgeProperties.java](file:///E:/workplace/teacher-AI/backend/block2-knowledge-rag/src/main/java/com/teacherai/block2/config/KnowledgeProperties.java)：支持 `app.kb.keyword-fallback-on-embed-error` 配置在外部向量服务不可用时显式降级入库并标注降级提示。

---

### B2（P1）：Python 无法运行（HTTP 403 / 业务码 40301）

- **确认根因**：
  - 从原运行实例（`127.0.0.1:18084`，项目 `proj-ab41c87f1594` v1 `blk_code_01`）直接提取实际失败源码，确认为标准二分查找脚本包含 `if __name__ == "__main__":`。
  - [debug.py](file:///E:/workplace/teacher-AI/backend/block5-code-sandbox/src/main/resources/sandbox/debug.py) 原规则 `node.id.startswith("_")` 将标准入口 `__name__`、占位循环变量 `_` 与单下划线辅助函数名一并拦截，且未输出命中规则名与行号；同时 `exec(code, {"__builtins__": safe, "__name__": "lesson"})` 将 `__name__` 设为 `"lesson"` 而非 `"__main__"`，导致入口块无法执行。
  - 此外，前端 [useDebugSession.js](file:///E:/workplace/teacher-AI/frontend/src/composables/useDebugSession.js) 捕获异常后用固定文案覆盖了后端返回的 40301 详细原因；Block 3 / Block 4 在提交课程版本前缺少真实沙箱 AST 兼容性预检。
- **实际修复**：
  1. **精准 AST 安全边界与脱敏诊断**（Block 5）：
     - 在 [debug.py](file:///E:/workplace/teacher-AI/backend/block5-code-sandbox/src/main/resources/sandbox/debug.py) 中严格保留全部安全红线（禁止 `Import`/`ImportFrom`、禁止 `open/exec/eval/compile/input/globals/locals/vars/dir/getattr/setattr/type/object/__import__/__builtins__`、禁止访问下划线内部属性及 `format/format_map/mro`、禁止装饰器与类继承、禁止写入 `__name__`），同时允许只读 `__name__`（并在 `exec` 环境中设为 `"__main__"`）、占位符 `_`、单下划线辅助名及安全教学语法（`AnnAssign`、`DictComp`/`SetComp`/`GeneratorExp`、`Delete`、`Starred`、`Assert`、`Lambda`、`Try/ExceptHandler/Raise`）。
     - 拦截时抛出带脱敏规则码与 1 起始行号的 `SandboxBlockedError`（如 `第 1 行使用了沙箱不支持的语法 [Import]`），支持 `checkOnly` 预检模式。
     - [PythonWorker.java](file:///E:/workplace/teacher-AI/backend/block5-code-sandbox/src/main/java/com/teacherai/block5/runtime/PythonWorker.java) 记录脱敏规则/行号日志并在 `BusinessException.detail` 中返回 `rule` 与 `line`，新增静态 `preflight()` 方法。
  2. **跨区块沙箱预检契约与提示词校准**（`common-contract` + Block 5 + Block 3 + Block 4）：
     - 在 `common-contract` 新增只读契约 [CodePreflightService.java](file:///E:/workplace/teacher-AI/backend/common-contract/src/main/java/com/teacherai/contract/sandbox/CodePreflightService.java) 与 [CodePreflightResultDTO.java](file:///E:/workplace/teacher-AI/backend/common-contract/src/main/java/com/teacherai/contract/sandbox/CodePreflightResultDTO.java)，由 Block 5 [PythonSandboxPreflightService.java](file:///E:/workplace/teacher-AI/backend/block5-code-sandbox/src/main/java/com/teacherai/block5/runtime/PythonSandboxPreflightService.java) 实现，严守五区块物理隔离红线。
     - [LessonCandidateValidator.java](file:///E:/workplace/teacher-AI/backend/block3-orchestration/src/main/java/com/teacherai/block3/service/LessonCandidateValidator.java) 与 [LessonQualityGateValidator.java](file:///E:/workplace/teacher-AI/backend/block4-lesson-export/src/main/java/com/teacherai/block4/validator/LessonQualityGateValidator.java) 在提交版本与局部修改前对基准代码和所有变体执行真实沙箱预检；不合格代码直接回流 Block 3 定向修复。
     - 校准 [lesson_generate.txt](file:///E:/workplace/teacher-AI/backend/block3-orchestration/src/main/resources/prompts/lesson_generate.txt) 与 [lesson_repair.txt](file:///E:/workplace/teacher-AI/backend/block3-orchestration/src/main/resources/prompts/lesson_repair.txt) 中的沙箱规则约束。
  3. **前端精准报错展示**：更新 [useDebugSession.js](file:///E:/workplace/teacher-AI/frontend/src/composables/useDebugSession.js)，直接展示后端返回的规则与行号诊断信息，并在 40301 时将状态置为 `BLOCKED`。

---

### B3（P1）：生成契约不稳定（`START_ARRAY` / 截断 EOF）

- **确认根因**：
  1. `OpenAiCompatibleModelAdapterClient.generateStructured()` 未传递 OpenAI/DeepSeek 兼容的 `response_format: {"type": "json_object"}`，且硬编码 `max_tokens = 4096`，导致长互动课时（多块 + 源码 + 变体 + 自测）被截断报 `Unexpected end-of-input`。
  2. [AiProperties.java](file:///E:/workplace/teacher-AI/backend/block1-infra-ai/src/main/java/com/teacherai/block1/ai/AiProperties.java) 将 `readTimeoutMs` 上限钳死在 `60000ms`，覆盖了 `application-deepseek.properties` 配置的 `180000ms`。
  3. [JsonPayloadCleaner.java](file:///E:/workplace/teacher-AI/backend/block1-infra-ai/src/main/java/com/teacherai/block1/ai/JsonPayloadCleaner.java) 的全局正则 `CODE_FENCE_PATTERN` 会误匹配原始 JSON 字符串内部 `markdownContent` 里的 ```` ```python ... ``` ```` 代码围栏，且在遇到前置非 JSON 方括号（如 `[提示]`）时优先截取 `[` 导致 `START_ARRAY`。
  4. [AgentChatPane.vue](file:///E:/workplace/teacher-AI/frontend/src/components/AgentChatPane.vue) 在 `POST /generate` 发生非 40903 错误时仍将 `sessionStatus` 置为 `GENERATING` 且不释放 `generating` 锁。
- **实际修复**：
  - 修复 [JsonPayloadCleaner.java](file:///E:/workplace/teacher-AI/backend/block1-infra-ai/src/main/java/com/teacherai/block1/ai/JsonPayloadCleaner.java)：仅当代码围栏位于 JSON 根节点外层时剥离，绝不触碰内部围栏；期望对象时区分前置自然语言方括号与真实顶层数组，真实顶层数组原样保留交由反序列化校验拒绝（绝不静默取数组第一个元素）。
  - 升级 [OpenAiCompatibleModelAdapterClient.java](file:///E:/workplace/teacher-AI/backend/block1-infra-ai/src/main/java/com/teacherai/block1/ai/OpenAiCompatibleModelAdapterClient.java) 与 [AiProperties.java](file:///E:/workplace/teacher-AI/backend/block1-infra-ai/src/main/java/com/teacherai/block1/ai/AiProperties.java)：
    - 按场景配置 Token 预算（`LESSON_GENERATE`/`LESSON_REPAIR`: `8192`，`INTENT_EXTRACT`: `2048`，`LESSON_PATCH`: `4096`），放宽 `readTimeoutMs` 上限至 `300000ms`。
    - 默认启用 `response_format: {"type": "json_object"}`（若上游 HTTP 400 明确不支持则自动降级重发）。
    - 解析前进行 `JsonNode` 根节点类型与必填结构校验，记录脱敏的 `finish_reason`、原始/清洗长度、结构形状与错误字段路径，按失败类型（截断 / 根节点非对象 / 字段校验失败）执行有限次（默认最多重试 2 次）差异化定向重试。
  - 修复 [AgentChatPane.vue](file:///E:/workplace/teacher-AI/frontend/src/components/AgentChatPane.vue) `triggerGenerate()` 异常处理：仅在 `40903` 时维持 `GENERATING`，其他失败正确恢复按钮与状态。

---

### B4（P2）：导出格式异常（PPTX / DOCX 露出原始 Markdown）

- **确认根因**：
  - [OfficeRenderer.java](file:///E:/workplace/teacher-AI/backend/block4-lesson-export/src/main/java/com/teacherai/block4/service/OfficeRenderer.java) 直接将 `markdownContent` 按换行拆分为纯文本写入 `XWPFRun` / `XSLFTextBox`，导致 `##`、`**`、`` ` ``、`>`、`| table |` 原样暴露；PPTX 按固定 44 字符 / 13 行粗暴截断，未区分中英文宽度、标题或代码块。
- **实际修复**：
  - 新增确定性 Markdown 块级/行内解析器 [MarkdownBlockParser.java](file:///E:/workplace/teacher-AI/backend/block4-lesson-export/src/main/java/com/teacherai/block4/service/MarkdownBlockParser.java)，完整解析标题层级、粗体、斜体、粗斜体、行内代码、链接、无序/有序列表、引用块、围栏代码块、Markdown 表格与分割线，保留数学公式与代码原始字符（严禁正则粗暴删除符号）。
  - 重构 [OfficeRenderer.java](file:///E:/workplace/teacher-AI/backend/block4-lesson-export/src/main/java/com/teacherai/block4/service/OfficeRenderer.java)：
    - **DOCX**：封面分页、标题层级与 `keepNext`、粗/斜/行内 `Consolas` 浅底色、带左边框与底色的引用块、缩进列表、原生 `XWPFTable`、`Consolas` 浅底完整代码块。
    - **PPTX**：16:9 宽屏顶部色条与页脚编号、按中英文显示宽度加权动态分页防溢出、富文本 `XSLFTextRun`、原生 `XSLFTable` 独立页、完整代码分页框；同时保证习题题干、解析与术语表均经过行内 Markdown 富文本渲染。
    - 无代码课程不渲染任何代码区块或占位；现有 HTML 离线交互渲染保持完好。

---

### B5（P2）：离线错误误报为服务端 500 且清空画布

- **确认根因**：
  1. [http.js](file:///E:/workplace/teacher-AI/frontend/src/api/http.js) 在无 `error.response` 时将错误码兜底为 `50000`，命中 `code >= 50000` 进而弹出「服务端异常 (500) / Network Error」。
  2. [ArtifactCanvasPane.vue](file:///E:/workplace/teacher-AI/frontend/src/components/ArtifactCanvasPane.vue) 在 `loadSnapshot()` 发起请求前就提前置空 `snapshot.value = null` 并修改 `selectedVersionId`，导致断网切版本时画布被清空且版本选择器与展示内容脱节。
- **实际修复**：
  - 新增纯函数分类器 [errorClassifier.js](file:///E:/workplace/teacher-AI/frontend/src/api/errorClassifier.js) 并接入 [http.js](file:///E:/workplace/teacher-AI/frontend/src/api/http.js)：精确区分 `CANCELED`（静默）、`TIMEOUT`、`OFFLINE`、`NETWORK`、`CONFLICT(409/40901)`、真实 `SERVER(HTTP >= 500)` 与 `BUSINESS`，严禁网络错误伪装为 500。
  - 更新 [ArtifactCanvasPane.vue](file:///E:/workplace/teacher-AI/frontend/src/components/ArtifactCanvasPane.vue) 与 [LessonCanvasView.vue](file:///E:/workplace/teacher-AI/frontend/src/components/artifact/LessonCanvasView.vue)：
    - 同项目切换版本时原子保留旧画布与版本选择器，仅在新版本请求成功且未过期时切换；失败时展示非破坏性内联错误提示条与「重试加载」按钮，并监听浏览器 `online` 事件支持网络恢复自动/手动重载。
    - 跨项目切换时严格作废请求令牌并立即清空旧项目版本与快照，杜绝跨项目内容泄漏。

---

### B6（P3）：局部修改后课程内容一致性问题

- **确认根因**：
  - `PersistentLessonService.rewrite()` 未传入整课标题、学习目标与全课大纲，仅向模型索要 `markdownContent`，且 `LessonService.applyPatch()` 固定沿用旧 `block.title()`，导致将导入案例改为图书编号后块标题仍停留为旧案例名称。
- **实际修复**：
  - 在 [PersistentLessonService.java](file:///E:/workplace/teacher-AI/backend/block4-lesson-export/src/main/java/com/teacherai/block4/service/PersistentLessonService.java) 与 [LessonService.java](file:///E:/workplace/teacher-AI/backend/block4-lesson-export/src/main/java/com/teacherai/block4/service/LessonService.java) 引入内部 `RewriteResult(markdownContent, suggestedTitle, consistencyNote)`：
    - `LESSON_PATCH` 提供 `lessonTitle`、`learningObjectives`、`lessonOutline`、`currentBlockTitle`、目标块与相邻上下文。
    - 仅当目标块原标题与新正文明显不一致时同步目标块标题，绝不擅自改写其他未指定块；若存在跨块一致性复核点，生成 `consistencyNote` 写入版本 `commitNote` 并在 [LessonCanvasView.vue](file:///E:/workplace/teacher-AI/frontend/src/components/artifact/LessonCanvasView.vue) 中以非阻塞提示提醒教师复核；历史版本严格不可变。

---

## 二、新增核心需求：教学内容类型判断与代码调试区块动态联动

1. **教学意图识别与自测解耦（`common-contract` + Block 3）**：
   - 在 [IntentSnapshotDTO.java](file:///E:/workplace/teacher-AI/backend/common-contract/src/main/java/com/teacherai/contract/chat/IntentSnapshotDTO.java) 新增可空字段 `Boolean needExercise`（保留 7 参/10 参构造兼容历史调用与缺少该字段的历史 JSON），彻底解耦课堂自测与代码实验。
   - 更新 [intent_extract.txt](file:///E:/workplace/teacher-AI/backend/block3-orchestration/src/main/resources/prompts/intent_extract.txt)、[intent_schema.txt](file:///E:/workplace/teacher-AI/backend/block3-orchestration/src/main/resources/prompts/intent_schema.txt) 与 [IntentRules.java](file:///E:/workplace/teacher-AI/backend/block3-orchestration/src/main/java/com/teacherai/block3/service/IntentRules.java)：基于教学内容本质与教师明确意图综合判断 `needCodeDemo`，非编程学科与计算机纯理论默认 `false`，教师明确开关最高优先，完整支持多轮 `true -> false` 与 `false -> true`。
2. **区块三生成、校验与修复**：
   - 更新 [lesson_generate.txt](file:///E:/workplace/teacher-AI/backend/block3-orchestration/src/main/resources/prompts/lesson_generate.txt)、[lesson_schema.txt](file:///E:/workplace/teacher-AI/backend/block3-orchestration/src/main/resources/prompts/lesson_schema.txt)、[lesson_repair.txt](file:///E:/workplace/teacher-AI/backend/block3-orchestration/src/main/resources/prompts/lesson_repair.txt) 与 [LessonCandidateValidator.java](file:///E:/workplace/teacher-AI/backend/block3-orchestration/src/main/java/com/teacherai/block3/service/LessonCandidateValidator.java)：
     - `needCodeDemo=false` 时严禁 `CODE` 块与任何块上的 `codePayload`，修复阶段禁止重新插入代码；
     - `needExercise=true` 时独立强制要求完整 `EXERCISE` 块；
     - `needCodeDemo=true` 时强制执行真实 Python 沙箱 AST 预检。
3. **区块四质量门禁、渲染与导出**：
   - 后端 [LessonQualityGateValidator.java](file:///E:/workplace/teacher-AI/backend/block4-lesson-export/src/main/java/com/teacherai/block4/validator/LessonQualityGateValidator.java) 与前端兜底门禁 [lessonKernel.js](file:///E:/workplace/teacher-AI/frontend/src/kernel/lessonKernel.js) 均对无代码课程返回 `PASS`（不再报 `WARN`）。
   - HTML、DOCX、PPTX 导出对无代码课程不生成任何代码卡片、断点、变体或空白占位。
4. **前端工作台动态联动与状态隔离**：
   - [lessonKernel.js](file:///E:/workplace/teacher-AI/frontend/src/kernel/lessonKernel.js) 新增 `runnableCodeBlocks()` 与 `resolveArtifactTabs()`；
   - [ArtifactCanvasPane.vue](file:///E:/workplace/teacher-AI/frontend/src/components/ArtifactCanvasPane.vue) 仅在当前版本存在有效可运行代码时展示「代码沙箱」标签（彻底消除「代码沙箱 0」）；无代码时卸载 `CodeSandboxView` 自动释放调试会话并清除旧断点/变量/输出；若切换前停留在代码沙箱，切换到无代码课程/版本后自动退回「教案画布」；历史版本按自身实际内容动态判断。

---

## 三、修改文件与所属区块清单

| 区块 | 修改 / 新增文件 |
| --- | --- |
| `common-contract` | `IntentSnapshotDTO.java`、`CodePreflightResultDTO.java`（新增）、`CodePreflightService.java`（新增） |
| `block1-infra-ai` | `AiProperties.java`、`LocalTextEmbeddingEngine.java`（新增）、`JsonPayloadCleaner.java`、`OpenAiCompatibleModelAdapterClient.java`、`MockModelAdapterClient.java`、`JsonPayloadCleanerTest.java`、`OpenAiCompatibleModelAdapterClientTest.java`（新增） |
| `block2-knowledge-rag` | `KnowledgeProperties.java`、`VectorIndexService.java`、`KnowledgeRetrievalServiceImpl.java`、`MaterialParseWorker.java`、`MaterialService.java`、`MaterialController.java`、`Block2PipelineIntegrationTest.java`、`Block2ReindexAndFallbackTest.java`（新增） |
| `block3-orchestration` | `IntentRules.java`、`LessonCandidateValidator.java`、`intent_extract.txt`、`intent_schema.txt`、`lesson_generate.txt`、`lesson_schema.txt`、`lesson_repair.txt`、`IntentRulesTest.java`、`LessonCandidateValidatorTest.java` |
| `block4-lesson-export` | `MarkdownBlockParser.java`（新增）、`OfficeRenderer.java`、`LessonService.java`、`PersistentLessonService.java`、`LessonQualityGateValidator.java`、`OfficeRendererRegressionTest.java`（新增）、`LessonConsistencyPatchTest.java`（新增） |
| `block5-code-sandbox` | `debug.py`、`PythonWorker.java`、`PythonSandboxPreflightService.java`（新增）、`PythonWorkerTest.java` |
| `app-bootstrap` | `application.yml` |
| `frontend` | `errorClassifier.js`（新增）、`http.js`、`endpoints.js`、`lessonKernel.js`、`useDebugSession.js`、`AgentChatPane.vue`、`ArtifactCanvasPane.vue`、`LessonCanvasView.vue`、`KnowledgeBaseView.vue`、`errorClassifier.test.js`（新增）、`lessonKernel.test.js` |
