# MODULE 04｜区块 4：课时版本管理与渲染导出（Version & Export）

> **认领状态**：开放选岗
> **标签**：不可变版本快照 + 乐观锁冲突检测 + 多格式导出

| 项目 | 说明 |
| --- | --- |
| 所属代码模块 | `block4-lesson-export` |
| 推荐适配同学 | 扎实后端思维、对数据一致性/版本控制、模板引擎和文档生成感兴趣的同学 |
| 数据表前缀 | `lesson_`（版本快照表、稳定块索引表、导出任务表） |
| 核心技术栈 | Spring Boot、乐观锁/快照建模、Thymeleaf/Freemarker、Apache POI |
| 依赖外部模块 | 仅对话改写时调用区块 1（`ModelAdapterClient`）与 `TaskEventPublisher` |
| 难度与工作量 | 技术难度 ★★★★☆ \| 独立度 ★★★★★ \| 工程设计感最强（类 Git 快照） |

---

## 一、模块定位与业务边界

区块 4 是课时的“资产管家与出版中心”。AI 生成的课时绝不是一团改完就丢的纯文本，而是一棵由“稳定块 ID（Block ID）”组成的结构化内容树。本模块保证每次保存都产生只读的不可变快照（v1 → v2 → v3），支持教师精准选中某一块进行手改或 AI 限定范围补丁改写，具备严格的基准版本冲突检测（防覆盖），并能将任意历史版本一键渲染为可浏览的 HTML 预览或导出为可交付的 PPTX/DOCX 课件。

### 边界防扯皮清单（明确做什么 & 不做什么）

- **【本模块必须做】**
  1. 定义课时标准 JSON 结构（`LessonCandidateDTO` / `LessonBlockDTO`）及严格校验器；
  2. 不可变版本快照存储与版本回溯查询；
  3. 局部修改服务（基准版本冲突拦截返回 409、手改与 AI 限定范围补丁合并、确保未选中块零改动）；
  4. 渲染指定版本为 HTML 预览页；
  5. 异步导出 HTML/PPTX/DOCX 文件并提供下载；
  6. 向区块 5 提供只读的代码块查询接口。
- **【本模块绝对不做】**
  - 不做原始上传课件的解析和 RAG 检索（归区块 2）；
  - 不做从零开始的多轮聊天意图提取（归区块 3）；
  - 不执行任何代码运行或断点调试（归区块 5）。

---

## 二、详细功能实现清单

### 2.1 课时结构模型与候选校验器

- **稳定块模型设计**：一份课时由有序的 `LessonBlockDTO` 列表构成，每个块拥有跨版本稳定的 `blockId`（如 `blk_intro_01`、`blk_kp_02`、`blk_code_01`）、`blockType`（`INTRO` / `KNOWLEDGE` / `CODE` / `EXERCISE` / `SUMMARY`）、`title`、`markdownContent`、`codePayload`（仅 `CODE` 类型含 `language` 与 `sourceCode`）、`citedChunkIds`（证据引用列表）。
- **多维规则校验（Validator）**：在落库前强制检查：
  1. 课时标题与教学目标非空；
  2. 块列表非空且每个 `blockId` 唯一合法；
  3. 至少包含 1 个 `KNOWLEDGE` 块；
  4. 若为 `CODE` 块则 `language` 与 `sourceCode` 不可为空；
  5. 引用列表字段格式合法（可选调区块 2 校验 `chunkId` 真实性）。返回明细错误列表供区块 3 自动修复。

### 2.2 不可变版本快照与块级修改服务（核心亮点）

- **不可变快照原则**：严禁在数据库里直接 `UPDATE` 历史版本的正文内容！首版保存为 `versionNo = 1`；任何修改校验通过后都以 `parentVersionId` 指向基准版本，生成全新只读记录（v2、v3…），天然支持随时对比与回退。
- **基准版本冲突检测（乐观锁思想）**：教师发起修改时必须携带 `baseVersionId`、目标 `blockId` 与修改方式（`MANUAL` 手改正文 / `AI_PATCH` 对话意见）。服务端读取项目当前最新版本 `currentVersionId`，若 `baseVersionId != currentVersionId`，直接拒绝修改并返回 HTTP `409 Conflict`（错误码 `40901`，附带最新版本号），防止多人或多标签页互相静默覆盖。
- **限定范围补丁（Scoped Patch）**：若是 AI 对话改写，仅将目标块原文、前后相邻块摘要及教师修改意见发送给区块 1 生成“单块补丁”，在代码层仅替换该 `blockId` 的内容，确保其余所有块的 `blockId` 与正文 100% 保持原样，不发生意外漂移。

### 2.3 HTML 预览渲染与多格式异步导出

- **版本 HTML 预览渲染**：使用 Thymeleaf 或 Freemarker 模板引擎，将指定版本快照渲染为排版整洁、包含目录、知识点卡片、引用角标与代码高亮样式的独立 HTML 页面，存储至本地产物目录并返回预览 URL。
- **PPTX / DOCX / HTML 异步导出**：接收用户选定的 `versionId` 与导出格式，创建导出任务并读取对应不可变快照：
  1. **DOCX**（Apache POI `XWPFDocument`）生成含封面、目录结构、分节讲义、代码块底纹与参考来源附录的 Word 教案；
  2. **PPTX**（Apache POI `XMLSlideShow`）按块自动分页生成标题页、知识点要点页与代码展示页；
  3. **HTML** 直接打包单页可离线打开文件。完成后推送下载链接。

---

## 三、核心技术要求与性能指标

| 要求类别 | 具体技术指标与实现规范 |
| --- | --- |
| 并发与事务安全 | 提交新版本（版本号递增与最新版本指针更新）必须放在数据库事务中，配合数据库唯一约束 `UNIQUE(lesson_id, version_no)` 或乐观锁版本号，确保并发提交绝不产生重复版本号。 |
| 导出库与字体兼容 | 使用 Apache POI 5.x 生成 `.docx` 与 `.pptx`；导出文件必须在 Microsoft Office 与 WPS 中均能无报错打开，中文无乱码，长文本在 PPT 中具备基础字符截断或自动分页防溢出。 |
| HTML 渲染安全 | 将 Markdown 转为 HTML（如使用 CommonMark-Java）时做好基础 XSS 转义，代码块使用 `<pre><code>` 标签规范输出。 |
| 只读查询性能 | 向区块 5 暴露的 `getCodeBlocks(versionId)` 响应时间 ≤ 50ms，且严禁暴露版本写入权限。 |

---

## 四、数据存储设计（表前缀：`lesson_`）

| 表名 | 核心字段 | 字段类型与约束 | 业务说明 |
| --- | --- | --- | --- |
| `lesson_version` | `version_id`, `project_id`, `lesson_id`, `version_no`, `parent_version_id`, `title`, `snapshot_json`, `html_preview_path`, `commit_note`, `created_at` | `VARCHAR(36) PK`, `INT`, `LONGTEXT`, `VARCHAR(255)`; `UNIQUE(lesson_id, version_no)` | 不可变课时版本快照主表（只增不改） |
| `lesson_block` | `id`, `version_id`, `block_id`, `block_order`, `block_type`, `title`, `has_code` | `BIGINT PK`, `VARCHAR(36)`, `INT`, `VARCHAR(32)`, `BOOLEAN` | 稳定块轻量索引表（方便快速按块查询与抽取代码块） |
| `lesson_export_job` | `export_id`, `version_id`, `task_id`, `format`, `status`, `file_path`, `error_msg`, `created_at` | `VARCHAR(36) PK`, `VARCHAR(16)`, `VARCHAR(16)`, `VARCHAR(255)` | HTML/PPTX/DOCX 导出记录与产物路径表 |

---

## 五、接口契约规范

### 5.1 对外暴露的 Java 内部接口（位于 `common-contract` 模块）

```java
// 1. 供区块 3（教学编排）调用的校验与首版提交接口
public interface LessonVersionService {
    ValidationResultDTO validateCandidate(LessonCandidateDTO candidate);
    VersionCommitResultDTO commitAndRenderHtml(String projectId, LessonCandidateDTO candidate, String commitNote);
}

// 2. 供区块 5（代码互动沙箱）调用的只读代码示例查询接口
public interface LessonCodeQueryService {
    List<CodeBlockDTO> getCodeBlocks(String versionId);
    Optional<CodeBlockDTO> getCodeBlock(String versionId, String blockId);
}
```

### 5.2 REST 接口清单（给前端调用）

| Method | REST 路径 | 核心入参 | 响应数据 | 关键错误码 |
| --- | --- | --- | --- | --- |
| `GET` | `/api/projects/{projectId}/versions` | Path: `projectId` | `List<LessonVersionSummaryDTO>`（按版本号倒序） | `40401` 项目不存在 |
| `GET` | `/api/versions/{versionId}` | Path: `versionId` | `LessonSnapshotDTO`（含全部 `blockId` 列表） | `40405` 版本不存在 |
| `GET` | `/api/versions/{versionId}/preview` | Path: `versionId` | HTML 预览文本或预览静态地址 | `40405` 版本不存在 |
| `POST` | `/api/versions/{versionId}/patches` | `baseVersionId`, `blockId`, `mode(MANUAL/AI_PATCH)`, `instructionOrContent` | `VersionCommitResultDTO`（新 `versionId` + 新预览地址） | `40901` 版本冲突 / `40406` 块不存在 |
| `POST` | `/api/versions/{versionId}/exports` | `format(HTML/PPTX/DOCX)` | `{ exportId, taskId, status }` | `40005` 不支持的导出格式 |
| `GET` | `/api/exports/{exportId}/download` | Path: `exportId` | 文件二进制流（`Content-Disposition: attachment`） | `40407` 产物未就绪 |

### 5.3 依赖的外部接口

- **区块 1 · `ModelAdapterClient`**：仅在 `AI_PATCH` 模式下调用 `generateStructured()` 生成单块补丁；手改模式与导出功能完全不依赖大模型。
- **区块 1 · `TaskEventPublisher`**：导出大文件时上报异步进度与下载产物地址。

---

## 六、独立自测策略与分阶段验收标准

| 阶段 | 核心交付物 | 可量化验收标准（含必测用例） |
| --- | --- | --- |
| **M1（第 1 周前半）** | 建表 SQL + 课时 JSON 夹具 + 校验器 + 两个 Mock 服务 | 交付 `MockLessonVersionService` 与 `MockLessonCodeQueryService`（内置 2 段可运行 Python/Java 示例代码供区块 5 开发）；单元测试覆盖合法 JSON 通过与缺项/重复 `blockId` 报错。 |
| **M2（第 2 周）** | 不可变版本库 + 409 冲突拦截 + HTML/DOCX/PPTX 导出 | 必测用例：① 提交 v1 后渲染出可读 HTML；② 对 v1 某块发起局部修改生成 v2，断言其他块内容完全一致；③ 故意再次传入 v1 作为 `baseVersionId` 发起修改，断言严格返回 HTTP 409；④ 导出的 `.docx` 和 `.pptx` 可本地正常打开且中文无乱码。 |
| **M3（第 3 周）** | 与区块 3/5/前端联调通过 | 承接区块 3 真实生成的课时并完成预览展示；前端能选块改字并看到版本号从 v1 升为 v2；区块 5 能正常拉取本模块中的代码块开展调试。 |

---

## 七、团队协作红线

1. **代码模块物理隔离**：所有人只能在自己负责的 Maven 子模块目录下开发。跨模块调用严禁直接 `import` 他人的 `Impl`、`Controller` 或 `Mapper`，必须只通过公共契约模块 `common-contract` 中定义的 Java Interface 和 DTO 通信。
2. **数据库表前缀隔离**：每个区块独立建表、独立读写，严禁跨模块执行 SQL JOIN 查询他人表。若需他人数据，必须调用对方暴露的 Java 契约接口。
3. **契约优先与 Mock 并行**：第 1 阶段（前 2~3 天）全员共同定稿 `common-contract` 接口，且每个接口提供方必须交付一个 Mock 假实现。开发期通过开关本地跑通自己的真实逻辑 + 别人的 Mock 逻辑，零阻塞并行。
4. **Git 分支与 PR 纪律**：每人从 `main` 拉取独立特性分支（`feat/block1` ~ `feat/block5`）。任何对 `common-contract` 的修改必须提交 Pull Request，并由组长及至少 1 名调用方成员 Review 通过后方可合入。
