# Teacher-AI 真实环境回归测试报告

- **测试日期**：2026-12-22
- **测试环境**：前端 `http://127.0.0.1:15176/`，后端 `http://127.0.0.1:18084/`
- **运行配置核实**（`GET /api/system/info`）：
  - `chatModel`: `deepseek-flash`（DeepSeek 官方 API）
  - `mockFlags`: `appAiMock=false`, `block2Rag=false`, `block3Chat=false`, `block4Lesson=false`, `block4Code=false`, `block5Runtime=false`（**全部 Mock 已关闭**）
  - Embedding：独立向量配置，未配置外部收费 Embedding 地址时由 `auto` 模式启用真实本地 256 维确定性双语 N-gram 向量引擎（`local-bilingual-ngram-256`）
  - Python 沙箱：本机 CPython `3.11.9` 受限子进程调试运行时（`-I -S -X utf8` + 内存/步数/输出上限 + AST 白名单）
- **交付评估结论**：**满足完整演示与当前交付条件**（全部 P1/P2/P3 缺陷及动态代码区块 A–G 场景在关闭全部 Mock 的真实环境中闭环通过；剩余非阻塞风险与未覆盖场景见第六节）。

---

## 一、自动化测试与构建结果

### 1. 后端 Maven 全量测试与打包（`mvn -B package`）

**结果**：**192 / 192 通过（0 失败，0 错误，0 跳过）**，`app-bootstrap-0.0.1-SNAPSHOT.jar` 构建成功。

| 模块 | 测试数 | 结果 | 关键新增回归覆盖 |
| --- | --- | --- | --- |
| `block1-infra-ai` | 15 | PASS | B1 向量客户端解耦与本地双语余弦区分度；B3 `START_ARRAY` 拒绝与重试、截断恢复、`json_object` 400 降级、内部代码围栏保护 |
| `block2-knowledge-rag` | 27 | PASS | B1 `POST /api/materials/{id}/reindex` 失败重试、旧索引维度不兼容保护、向量不可用时关键词降级检索 |
| `block3-orchestration` | 61 | PASS | 动态代码区块（`needCodeDemo` 多轮切换 + `needExercise` 解耦 + 历史 JSON 兼容）、非 CODE 块禁带 `codePayload`、提交前沙箱预检拦截 |
| `block4-lesson-export` | 49 | PASS | B4 DOCX/PPTX 富文本 Markdown、原生表格、源码逐字保真与无代码导出校验；B6 `AI_PATCH` 标题同步与跨块一致性提示、历史版本不可变 |
| `block5-code-sandbox` | 28 | PASS | B2 真实二分查找 `if __name__ == "__main__":` + 断点/单步/继续、安全边界反例（`import` / `eval` / `open` / `__import__` / `__class__` / `__name__=`）规则与行号诊断 |
| `app-bootstrap` | 12 | PASS | `ArchitectureGuardrailTest`（五区块物理隔离与表前缀红线）、全栈集成与双模式隔离 |

### 2. 前端测试与生产构建（`npm test` & `npm run build`）

- `npm test`（`node --test`）：**10 / 10 通过**（含 B5 错误分类器回归、动态代码沙箱标签隐藏与非代码质量门禁回归）。
- `npm run build`（Vite 8.4.1）：**构建成功**（0 错误）。

---

## 二、真实环境端到端 Bug 回归验证（B1–B6，全关闭 Mock）

| 编号 | 优先级 | 真实环境验证内容与实测证据 | 状态 |
| --- | --- | --- | --- |
| **B1** | P1 | 上传 `QA-binary-source.txt` → `SUCCEEDED`（49ms，256 维本地向量，1 条切片，定位 `L.1-4`）；调用 `POST /api/materials/{id}/reindex` → `SUCCEEDED`（18ms）；二分查找生成 v1 全部 8 个块真实引用 `chk-2bfaf9b7ca3a40fa`，浏览器点击引用芯片成功打开「引用证据」抽屉并显示原文与 `L.1-4`。 | **已修复并验证** |
| **B2** | P1 | 真实 DeepSeek 生成的二分查找基准代码、变体（`把循环条件改成 left < right`）及物理自由落体模拟代码均通过沙箱预检；浏览器内实测 `启动沙箱 -> READY -> 运行 -> PAUSED(第5行，Watch 显示 left/right/nums/target) -> 单步(第6行，mid="2") -> 继续 -> COMPLETED(stdout: 3/-1/-1) -> 结束` 及变体运行，零 403/40301；反例安全拦截全部通过。 | **已修复并验证** |
| **B3** | P1 | 真实 DeepSeek 连续完成 7 次完整课程生成（场景 C/A/B/D/E/F-v1/F-v2）+ 1 次 `AI_PATCH` + 7 次意图提取，后端日志 `deepseek-verify.log` 零 `ERROR`、零 `Structured JSON parse failed`；并发双发 `POST /sessions/{id}/generate` 实测返回 `200(0)` + `409(40903)`，无重复版本。 | **已修复并验证** |
| **B4** | P2 | 对真实生成的 v2 二分查找导出 `HTML`（54,006 B，含交互测验与代码）、`DOCX`（4,686 字符正文 + 40 行完整代码）与 `PPTX`（5,380 字符正文 + 42 行完整代码），逐页解析 OOXML 验证正文零原始 `##`/`**`/`` ` ``/`>` 符号（初测发现 PPTX 习题题干残留反引号并已当场修复复测归零）；小学数学 DOCX 导出 0 行代码且无异常符号。 | **已修复并验证** |
| **B5** | P2 | 真实 Chrome Headless CDP 开启 `Network.emulateNetworkConditions(offline=true)` 后从 v2 切 v1：未弹出「服务端异常 (500)」，页面展示「网络已断开：当前处于离线状态……（已保留当前展示的 v2 画布）」及「重试加载」按钮，v2 画布与版本选择器保持一致；恢复在线点击「重试加载」后顺利加载 v1 且错误条消失。 | **已修复并验证** |
| **B6** | P3 | 对二分查找 v1 首块执行 `AI_PATCH`（改为图书馆按书号找书案例）：v2 自动将块标题从「从猜数字到二分查找：为什么能一次排除一半」同步为「从书架上找一本书到二分查找：为什么能一次排除一半」，并附带跨块复核提示，其他块未改动，切回 v1 仍保留原标题与内容。 | **已修复并验证** |

---

## 三、新增需求场景验收结果（场景 A–G，真实环境）

| 场景 | 实测输入与意图识别结果 | 实测课时产物与 UI 表现 | 结论 |
| --- | --- | --- | --- |
| **A：小学数学** | 「给小学四年级学生准备一节10分钟的分数大小比较课程，包含例题和课堂自测。」→ `needCodeDemo=false`, `needExercise=true` | v1 含知识讲解、例题、1 个课堂自测与解析，**0 个 CODE 块**，`CODE_AND_BREAKPOINT_VALID=PASS`，DOCX 导出 0 行代码；浏览器右侧仅显示「教案画布 v1」「知识库切片 0」（隐藏代码沙箱），选择题点击 C 显示「回答正确」且「重置重测」正常。 | **PASS** |
| **B：普通数学** | 「给高中学生准备一节30分钟的二次函数课程，重点讲图像、顶点和对称轴。」→ `needCodeDemo=false` | v1 共 6 块，展示公式与图像教学案例，**0 个 CODE 块 / 0 个 `codePayload`**。 | **PASS** |
| **C：计算机编程** | 「给大二学生准备30分钟的二分查找课程，使用Python演示循环边界和未找到时的返回值。」→ `needCodeDemo=true` | v1/v2 含可运行 Python 代码、推荐断点、代码变体与真实资料引用；浏览器内断点暂停、单步、继续、变量 Watch、stdout 输出、变体切换与停止全链路通过。 | **PASS** |
| **D：计算机纯理论** | 「讲解计算机网络OSI七层模型，只讲理论和案例，不需要代码。」→ `needCodeDemo=false` | v1 共 6 块，纯理论与封装案例，**0 个 CODE 块**。 | **PASS** |
| **E：跨学科代码实验** | 「使用Python模拟自由落体运动，讲解重力加速度与位移的关系。」→ `needCodeDemo=true` | v1 生成无 `import` 的纯 Python 物理仿真代码，通过真实沙箱预检并在实测运行中正常暂停、单步与继续。 | **PASS** |
| **F：多轮修改** | Turn 1 要求 Python 演示二分查找 → `needCodeDemo=true` → 生成 v1（1 个 CODE 块）；Turn 2「取消代码实验，只保留原理、图示和自测。」→ `needCodeDemo=false`, `needExercise=true` → 生成 v2 | v2 含 0 个 CODE 块 + 2 个自测题；历史 v1 完整保留原代码块。 | **PASS** |
| **G：项目与版本切换** | 在真实浏览器中于「二分查找（有代码）」「小学数学（无代码）」「多轮切换（v1 有代码 / v2 无代码）」间反复切换并刷新页面 | 停留在代码沙箱切往数学课自动退回「教案画布」并隐藏沙箱标签；多轮项目 v2（隐藏沙箱）↔ v1（显示「代码沙箱 1」）↔ v2（隐藏沙箱）动态联动准确；刷新后恢复正确，无残留调试状态或串项目。 | **PASS** |

---

## 四、外部服务与基础设施真实运行状态

- **DeepSeek 官方 API**：正常（`deepseek-flash`，本轮全量真实验证调用均在首轮解析通过，无超时或 429/5xx 失败）。
- **Embedding 向量服务**：已与聊天模型完全分离；当前环境未配置外部付费 Embedding 服务地址，系统按 `app.ai.embedding.provider=auto` 自动运行真实本地 256 维确定性双语 N-gram 向量引擎（如需接入本地 Ollama / 第三方 OpenAI 兼容向量服务，仅需配置 `AI_EMBEDDING_BASE_URL` / `AI_EMBEDDING_API_KEY` / `AI_EMBEDDING_MODEL`，无需改代码）。
- **Python 调试沙箱**：正常（CPython 3.11.9，独立进程 + 128 MiB 内存上限 + 5000 步 + 16 KiB 输出 + 4s 单令超时 + 严格 AST 白名单）。

---

## 五、已修复 / 部分修复 / 未修复 / 环境阻塞清单

- **已修复并真实验证**：B1、B2、B3、B4、B5、B6、动态代码区块联动（场景 A–G）。
- **部分修复 / 未修复**：无。
- **环境阻塞**：无（外部独立 Embedding 服务因未提供凭证而未接入收费 API，已通过真实本地 256 维向量引擎完整打通闭环并保留独立 OpenAI 兼容配置能力）。

---

## 六、剩余风险与未覆盖场景

1. **视觉排版人工抽检**：已通过 OOXML 结构化校验确认 DOCX/PPTX 无原始 Markdown 符号、表格与代码块完整，但尚未在 WPS / Microsoft Office 桌面端逐页目视截屏复核复杂长公式与多列表格的视觉换行细节。
2. **多用户 / 多实例数据库并发**：本次真实环境使用单实例 H2 内存库并验证了同会话双并发 `POST /generate` 幂等（`200` + `40903`）；跨进程多实例 MySQL 8.0 下的高并发竞态与长时间弱网断线重连尚未覆盖。
3. **语义向量深度**：本地 256 维双语 N-gram 向量引擎对术语重合与字面近义召回稳定且零外部费用，但在纯跨词同义改写（无共享字词）的语义召回上弱于大型神经网络 Embedding 模型；若未来接入本地 Ollama（如 `bge-m3`）可一键通过 `AI_EMBEDDING_BASE_URL` 切换并用「重索引」迁移历史资料。
4. **音视频 ASR 与视觉帧分析**：本次未测试真实音频转写与视频关键帧抽取链路（DeepSeek 官方不提供 Whisper/Vision 端点，若启用需另配独立服务）。
