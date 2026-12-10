# MODULE 02｜区块 2：资料解析与本地知识检索（Knowledge & RAG）

> **认领状态**：开放选岗
> **标签**：文件处理 + 异步 Worker + 向量检索（RAG）

| 项目 | 说明 |
| --- | --- |
| 所属代码模块 | `block2-knowledge-rag` |
| 推荐适配同学 | 对文档解析、大模型 RAG 检索、异步任务/线程池感兴趣的同学 |
| 数据表前缀 | `kb_`（资料元数据、切片定位表 + 本地文件与索引存储） |
| 核心技术栈 | Spring Boot、Apache PDFBox/POI、异步线程池、向量相似度检索 |
| 依赖外部模块 | 仅依赖区块 1 的 `ModelAdapterClient` 与 `TaskEventPublisher` |
| 难度与工作量 | 技术难度 ★★★☆☆ \| 独立度 ★★★★☆ \| 简历含金量高（RAG 落地） |

---

## 一、模块定位与业务边界

区块 2 是整个系统的“本地知识库引擎”。在 AI 备课场景下，为了抑制大模型幻觉、确保生成的讲义严格忠实于教师上传的课件内容，必须先将静态课件（PDF/PPTX/DOCX/音视频）异步解析为带精确页码或时间戳的文本片段并建立向量索引，再供区块 3 在生成课时前按意图精准检索证据。

### 边界防扯皮清单（明确做什么 & 不做什么）

- **【本模块必须做】**
  1. 资料文件上传校验、原件本地持久化与 SHA-256 摘要计算；
  2. 后台异步解析工作器（Worker）与多格式解析适配；
  3. 保留“页码/时间段”定位的智能文本切片（Chunking）；
  4. 调区块 1 获取向量并写入本地向量索引；
  5. 提供按 `projectId`、意图快照和绑定资料 ID 过滤的 Top-K 证据检索接口。
- **【本模块绝对不做】**
  - 不直接请求外部大模型厂商的 HTTP 接口（必须调区块 1 的 `ModelAdapterClient`）；
  - 不做多轮对话和教学内容生成（归区块 3）；
  - 不做最终课件的 HTML/PPTX 导出渲染（归区块 4）。

---

## 二、详细功能实现清单

### 2.1 资料上传服务与异步任务派发

- **上传与原件落盘**：接收前端上传的资料文件及“引用用途”标签（如主教材、参考课件、实验指导、课堂视频）。校验文件扩展名与大小（单文件 ≤ 50MB），按 `/storage/materials/{projectId}/{materialId}.{ext}` 落盘并计算文件摘要防重复上传。
- **非阻塞任务创建**：写入 `kb_material` 表（初始状态 `PENDING`），调用区块 1 的 `TaskEventPublisher.createTask()` 生成 `taskId`，将解析任务投递至本地异步线程池/阻塞队列后，100ms 内立即向前端返回 `materialId` 与 `taskId`。

### 2.2 多格式异步解析工作器（Parser Worker）

- **策略模式按格式分流**：实现统一 `MaterialParser` 接口，至少提供 4 种解析实现：`PDFParser`（Apache PDFBox 按页抽取正文）、`PPTXParser`（Apache POI 按幻灯片编号抽取标题/正文/备注）、`DOCXParser`（按段落与标题层级抽取）、`TextMarkdownParser`（纯文本/代码文件）。
- **音视频按需多模态适配**：对于 MP3/MP4 等音视频资料，Worker 调用区块 1 的 `transcribeAudio()` 与 `analyzeKeyframes()`，获取带起止时间段（如 `00:01:20-00:02:05`）的转写文本和关键帧描述。
- **解析容错与状态上报**：单页或单文件解析异常时捕获明细错误，标记资料状态为 `FAILED` 并通过 `TaskEventPublisher` 推送失败原因，严禁导致后台 Worker 线程崩溃退出。

### 2.3 带来源定位的切片与本地向量索引

- **滑动窗口切片（保留证据锚点）**：按 300~500 字进行分块并保留 50~80 字重叠区（Overlap），避免知识点被生硬截断；每个切片必须严格记录 `sourceLocator`（如 “第 12 页” 或 “02:15-03:00”）与所属章节标题。
- **批量向量化与索引落盘**：将切片文本按每批 16~32 条调用区块 1 的 `ModelAdapterClient.embed()` 获取向量；将向量与 `chunkId` 写入本地向量索引（推荐轻量级方案：本地 Qdrant/Chroma 容器、Milvus Lite，或纯 Java 内存余弦相似度索引 + 本地序列化/数据库持久化，课堂阶段零运维成本）。
- **就绪标记与通知**：全部切片建索引完成后，更新 `kb_material` 状态为 `READY`，写入总切片数，并通过 SSE 推送解析完成事件。

### 2.4 绑定资料的证据检索服务（RAG Retrieval）

- **多维条件过滤检索**：接收区块 3 传入的 `projectId`、结构化意图（主题 + 关键词 + 知识点列表）以及教师显式绑定的 `boundMaterialIds`，先将查询文本向量化，再在限定资料范围内计算余弦相似度，辅以关键词/BM25 加权（混合检索加分项）。
- **精准证据返回**：返回 Top-K（默认 5~8 条）的 `EvidenceChunkDTO`，必须携带 `chunkId`、`materialId`、`materialName`、`content`、`sourceLocator`（页码/时间段）与匹配分 `score`，且过滤掉低于相似度阈值的噪声片段。

---

## 三、核心技术要求与性能指标

| 要求类别 | 具体技术指标与实现规范 |
| --- | --- |
| 文档解析依赖 | Apache PDFBox（PDF 解析）、Apache POI（PPTX/DOCX 解析）；解析过程必须确保 `InputStream` 正确关闭，避免文件句柄泄漏。 |
| 异步与并发控制 | 使用自定义 `ThreadPoolTaskExecutor`（配置核心线程数、最大线程数、有界队列及拒绝策略），严禁直接使用无界默认线程池或 `new Thread()`。 |
| 解析与检索性能 | 单份常规 30~50 页 PPT/PDF 解析入库耗时 ≤ 2 分钟（对齐赛题 A12 硬性指标）；单次 Top-K 证据检索响应耗时 ≤ 500ms。 |
| 本地向量方案选择 | 二选一：A) 极简零外部依赖方案——MySQL/SQLite 存 JSON/BLOB 向量 + 内存缓存执行余弦相似度（适合千级切片，启动极快）；B) Docker 部署轻量 Qdrant/Chroma（适合冲刺大赛扩展）。 |
| 数据一致性 | 删除资料接口必须同步清理：本地原件文件、`kb_material` 记录、`kb_chunk` 记录及对应的向量索引条目。 |

---

## 四、数据存储设计（表前缀：`kb_`）

| 表名 | 核心字段 | 字段类型与约束 | 业务说明 |
| --- | --- | --- | --- |
| `kb_material` | `material_id`, `project_id`, `file_name`, `file_type`, `usage_tag`, `file_path`, `sha256`, `status`, `chunk_count`, `error_msg`, `created_at` | `VARCHAR(36) PK`, `VARCHAR(255)`, `VARCHAR(16)`, `VARCHAR(32)`, `INT` | 资料原件元数据与解析状态机（PENDING/PARSING/READY/FAILED） |
| `kb_chunk` | `chunk_id`, `material_id`, `project_id`, `chunk_index`, `content`, `source_locator`, `token_count`, `embedding_json` | `VARCHAR(36) PK`, `INT`, `TEXT`, `VARCHAR(64)`, `LONGTEXT` | 带页码/时间定位的文本切片与向量存储（若用外部向量库则存 `vector_id`） |

---

## 五、接口契约规范

### 5.1 对外暴露的 Java 内部接口（位于 `common-contract` 模块，供区块 3 调用）

```java
public interface KnowledgeRetrievalService {
    /**
     * 按项目、教学意图及绑定资料范围检索带定位的证据片段
     * @param projectId        项目 ID
     * @param queryText        由教学意图拼接的检索查询词
     * @param boundMaterialIds 允许检索的资料 ID 列表（为空时检索该项目下全部 READY 资料）
     * @param topK             返回最大证据条数（默认 6）
     */
    List<EvidenceChunkDTO> searchEvidence(
        String projectId,
        String queryText,
        List<String> boundMaterialIds,
        int topK
    );

    /** 校验一组 chunkId 是否真实存在且归属当前项目（可选提供给区块 4 做引用核验） */
    Map<String, Boolean> verifyChunkIds(String projectId, List<String> chunkIds);
}
```

### 5.2 REST 接口清单（给前端调用）

| Method | REST 路径 | 核心入参 | 响应数据 | 关键错误码 |
| --- | --- | --- | --- | --- |
| `POST` | `/api/projects/{projectId}/materials` | `MultipartFile file`, `usageTag` | `{ materialId, taskId, status }` | `40002` 不支持的格式 / 文件过大 |
| `GET` | `/api/projects/{projectId}/materials` | Path: `projectId` | `List<MaterialSummaryDTO>` | `40401` 项目不存在 |
| `GET` | `/api/materials/{materialId}/chunks` | Path: `materialId`, `page`, `size` | `Page<EvidenceChunkDTO>`（调试查看切片） | `40403` 资料不存在 |
| `DELETE` | `/api/materials/{materialId}` | Path: `materialId` | `boolean`（清理文件+表+索引） | `40902` 正在解析中禁止删除 |

### 5.3 依赖的外部接口

- **区块 1 · `ModelAdapterClient`**：调用 `embed()` 获取切片和查询向量；处理音视频时调用 `transcribeAudio()` 与 `analyzeKeyframes()`。
- **区块 1 · `TaskEventPublisher`**：调用 `createTask()` 与 `updateProgress()` 汇报异步解析进度（20% 提取文本 → 60% 切片向量化 → 100% 索引就绪）。

---

## 六、独立自测策略与分阶段验收标准

| 阶段 | 核心交付物 | 可量化验收标准（含必测用例） |
| --- | --- | --- |
| **M1（第 1 周前半）** | 建表 SQL + `MockKnowledgeRetrievalService` + 文件上传接口 | 在 Mock 模式下返回 3 条固定带页码的 `EvidenceChunkDTO` 供区块 3 开工；上传接口可正确落盘并秒回 `materialId` 与 `taskId`。 |
| **M2（第 2 周）** | 多格式异步 Worker + 向量索引 + 单元测试 | 准备 3 份测试课件（PDF + PPTX + DOCX）及 1 份损坏文件。验收：正常文件全部从 `PENDING` 流转至 `READY` 且切片均带页码；损坏文件进入 `FAILED` 且有清晰错误信息；单元测试验证 Top-3 检索命中正确页码。 |
| **M3（第 3 周）** | 关闭 Mock 接入真实向量与区块 3 联调 | 通过组长前端上传真实课程 PPT，SSE 实时刷新解析完成；区块 3 发起检索时，仅返回当前绑定资料内的证据片段，零越权串库。 |

---

## 七、团队协作红线

1. **代码模块物理隔离**：所有人只能在自己负责的 Maven 子模块目录下开发。跨模块调用严禁直接 `import` 他人的 `Impl`、`Controller` 或 `Mapper`，必须只通过公共契约模块 `common-contract` 中定义的 Java Interface 和 DTO 通信。
2. **数据库表前缀隔离**：每个区块独立建表、独立读写，严禁跨模块执行 SQL JOIN 查询他人表。若需他人数据，必须调用对方暴露的 Java 契约接口。
3. **契约优先与 Mock 并行**：第 1 阶段（前 2~3 天）全员共同定稿 `common-contract` 接口，且每个接口提供方必须交付一个 Mock 假实现。开发期通过开关本地跑通自己的真实逻辑 + 别人的 Mock 逻辑，零阻塞并行。
4. **Git 分支与 PR 纪律**：每人从 `main` 拉取独立特性分支（`feat/block1` ~ `feat/block5`）。任何对 `common-contract` 的修改必须提交 Pull Request，并由组长及至少 1 名调用方成员 Review 通过后方可合入。
