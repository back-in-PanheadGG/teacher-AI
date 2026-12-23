# teacher-AI

AI 互动备课系统 —— Vue 3 + Element Plus（三栏式 AI Agent 智能体工作台）与 Spring Boot 4.2 多模块后端（5 区块物理隔离架构）。

```text
teacher-AI/
├── frontend/                  # Vue 3 + Vite + Element Plus 三栏式 AI Agent 工作台
├── backend/                   # Maven 父工程（Spring Boot 4.2 / JDK 21）
│   ├── common-contract/       # 跨模块契约：ApiResponse、ErrorCode、DTO、枚举、5 区块 Java 接口
│   ├── block1-infra-ai/       # 区块 1：基础设施、鉴权上下文、SSE 异步任务总线、AI/语音适配中台
│   ├── block2-knowledge-rag/  # 区块 2：资料解析与本地 RAG 检索（含 M1/M2 Mock 占位）
│   ├── block3-orchestration/  # 区块 3：多轮对话意图与教学编排（含 M1/M2 Mock 占位）
│   ├── block4-lesson-export/  # 区块 4：课时版本快照与多格式导出（含 M1/M2 Mock 占位）
│   ├── block5-code-sandbox/   # 区块 5：代码互动调试与受限沙箱（含 M1/M2 Mock 占位）
│   └── app-bootstrap/         # 唯一启动入口，聚合全部 block 与 OpenAPI 文档
├── docs/                      # 开发文档
│   ├── tasks/                 # 01~05 分区块任务书
│   ├── architecture/          # 后端架构全景图与 5 分钟代码讲解指南（backend-architecture.md）
│   └── sql/                   # 分模块建表脚本（01_sys.sql、02_kb.sql 已就绪）
└── storage/                   # 本地文件与临时音频存储（运行时自动创建，不入库）
```

---

## 一、模块职责与分工

| 模块 | 职责 | 数据表前缀 | 任务书 |
| --- | --- | --- | --- |
| `common-contract` | 跨模块共享的接口、DTO、错误码、角色/TTS/讲授/答疑/学习状态机契约 | — | [01](docs/tasks/01-infra-ai-workbench.md) |
| `block1-infra-ai` | 基础底座、角色/泛雅鉴权、SSE 任务总线、DeepSeek 流式与 TTS 供应商适配层 | `sys_` | [01](docs/tasks/01-infra-ai-workbench.md) |
| `block2-knowledge-rag` | 资料上传、多格式异步解析、切片与向量检索 | `kb_` | [02](docs/tasks/02-knowledge-rag.md) |
| `block3-orchestration` | 教师多轮备课对话、结构化意图提取与学科感知教学编排 | `chat_` | [03](docs/tasks/03-orchestration.md) |
| `block4-lesson-export` | 不可变版本快照、409 冲突检测、HTML/PPTX/DOCX 导出与只读快照查询 | `lesson_` | [04](docs/tasks/04-lesson-export.md) |
| `block5-code-sandbox` | 统一调试协议、Python 断点沙箱、安全熔断与学生发布态权限校验 | `sandbox_` | [05](docs/tasks/05-code-sandbox.md) |
| `block6-course-lecture` | 结构化 AI 讲授脚本生成/编辑、不可变版本发布、学生选课与泛雅集成 API | `lecture_` | [06](docs/tasks/06-course-lecture.md) |
| `block7-realtime-qa` | 学生实时打断、SSE 流式多轮答疑、真实证据防幻觉与跨学生隔离 | `qa_` | [07](docs/tasks/07-realtime-qa.md) |
| `block8-adaptive-learning` | 8 态自适应学习状态机、理解度评估、补讲小测、精准续接与掌握度持久化 | `learn_` | [08](docs/tasks/08-adaptive-learning.md) |
| `frontend/src/student` | Block 9 独立学生端（选课门户、语音讲授听课室、实时打断答疑、泛雅嵌入页） | — | [09](docs/tasks/09-student-frontend.md) |
| `app-bootstrap` | 启动入口，聚合全部 8 个后端区块、架构守卫与 OpenAPI 文档 | — | [01](docs/tasks/01-infra-ai-workbench.md) |

> 新增详细文档：[九区块架构文档](docs/architecture/backend-architecture.md) · [开放接口文档](docs/api/smart-course-api.md) · [数据库迁移与部署指南](docs/deployment-and-env.md) · [环境变量示例](.env.example) · [A12 评测方案](eval/a12-benchmark/README.md)

---

## 二、开发环境配置（全员统一）

### 2.1 必备软件与版本锁定

| 工具 / 运行时 | 推荐版本 | 适用范围 | 验证命令 |
| --- | --- | --- | --- |
| **JDK** | **21 (LTS)**（严禁低于 21） | 全员后端 | `java -version` |
| **Apache Maven** | **3.9.x** | 全员后端 | `mvn -v` |
| **Node.js & npm** | **24.12+**（支持 24.x / 25.x） | 前端 / 全链路联调 | `node -v && npm -v` |
| **Git** | 2.40+ | 全员 | `git --version` |
| **MySQL**（可选） | **8.0+** | M2/M3 持久化联调（默认开发期已内置 H2 内存库） | `mysql --version` |
| **Python 3**（可选） | **3.10+** | 区块 5（受限 CPython 子进程调试） | `python --version` |
| **Docker**（可选） | 24+ | 区块 2（可选 Qdrant/Chroma）、区块 5（加分项容器隔离） | `docker --version` |

### 2.2 核心框架版本与编码注意事项（重要）

- **后端框架**：Spring Boot **4.2.0**（Spring Framework 7.1 + Jakarta EE 11）+ SpringDoc OpenAPI **3.2.1**。
- **Jackson 3 包名提醒**：Spring Boot 4 默认注入 **Jackson 3**，业务代码中注入 `ObjectMapper`、`JsonNode` 请导入 `tools.jackson.databind.*`（不要误导为 Jackson 2 的 `com.fasterxml.jackson.databind.*`）；注解（如 `@JsonProperty`）仍使用 `com.fasterxml.jackson.annotation.*`。
- **Web 测试依赖**：Spring Boot 4 中 `MockMvc` / `@AutoConfigureMockMvc` 位于 `spring-boot-starter-webmvc-test`。
- **子模块按需加依赖**：`block2~5` 当前 `pom.xml` 仅保留最小依赖（`common-contract` + `spring-boot-starter-webmvc`），各区块请在**自己的子模块 `pom.xml`** 中按任务书引入专属依赖（例如区块 2 引入 JPA/PDFBox/POI，区块 4 引入 JPA/Thymeleaf/POI/CommonMark 等），**不要往父 POM 公共区或他人模块乱塞依赖**。
- **前端框架**：Vue **3.5.46** + Vite **8.4.1** + Element Plus + Axios。

### 2.3 本地私有配置（数据库 & 云端大模型 API Key）

项目默认零外部依赖即可直接启动（内置 H2 MySQL 兼容内存库 + 全模块 Mock 开关开启）。

如需切换 **真实大模型 API**、**本地 MySQL 8.0** 或 **关闭自己负责区块的 Mock 开关**，请复制模板文件创建本地私有配置（**已被 `.gitignore` 忽略，绝不可入库**）：

```bash
cp backend/app-bootstrap/src/main/resources/application-local.yml.example \
   backend/app-bootstrap/src/main/resources/application-local.yml
```

1. **云端模型 API Key 注入（任选其一，严禁硬编码到代码或 `application.yml`）**：
   - 方式 A：在 `application-local.yml` 中配置 `app.ai.mock: false`、`app.ai.base-url`、`app.ai.api-key`、`app.ai.chat-model`（支持 DeepSeek、通义千问 DashScope、智谱 GLM、OpenAI 等所有 OpenAI 兼容协议）。
   - 方式 B：通过系统环境变量注入：
     ```bash
     AI_BASE_URL=https://api.deepseek.com/v1
     AI_API_KEY=sk-your-real-key
     AI_CHAT_MODEL=deepseek-chat
     ```
2. **切换本地 MySQL 8.0**：
   - 在 MySQL 中建库 `CREATE DATABASE teacher_ai DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;`
   - 依次执行 `docs/sql/01_sys.sql` 及各区块建表脚本 `02_kb.sql` ~ `05_sandbox.sql`
   - 取消 `application-local.yml` 中 `spring.datasource.*` 的注释并填入本地账号密码。

---

## 三、快速启动与验收

### 本地演示

在 `frontend` 目录执行 `npm ci` 安装依赖，然后执行 `npm run demo`。启动器会构建并启动后端和工作台，默认使用前端端口 `15174`、后端端口 `18082`，并打印可打开的地址。再次执行会复用已验证的演示服务。可用 `TEACHER_AI_FRONTEND_PORT` 和 `TEACHER_AI_BACKEND_PORT` 指定起始端口。

演示使用 H2 内存库和真实资料解析。向导主题、时长和实验开关会用于生成演示课时。内置调试示例使用模拟轨迹展示断点、变量和输出。

### 本地验证正式版本服务和 Python 调试

在 `backend` 目录运行 `mvn -B package`，然后在 PowerShell 中启动打包后的服务。

```powershell
java -jar (Get-Item app-bootstrap/target/*.jar).FullName --server.address=127.0.0.1 --teacherai.mock.block2-rag=false --teacherai.mock.block3-chat=false --teacherai.mock.block4-lesson=false --teacherai.mock.block4-code=false --teacherai.mock.block5-runtime=false
```

在 `frontend` 目录运行 `npm run dev`。上述配置保留区块 1 模拟模型和语音，可解析新课向导及常用追问，实验代码使用单链表示例。

- 正式模式按项目从 v1 开始追加版本。H2 自动加载 `docs/sql/04_lesson.sql`，默认内存库重启后清空，MySQL 环境须先执行该脚本。两种模式的 Office 导出都使用 Apache POI。
- 请安装 Python 3.10+，可通过 `--app.sandbox.python=python3` 或解释器绝对路径指定命令。每个调试会话使用独立进程，支持基本表达式、循环、函数和普通数据类。禁止导入、文件访问和动态求值。限制为 10 个会话、128 MiB 进程内存、每次指令 4 秒、5000 步、16 KiB 输出。闲置 3 分钟后定期回收。
- 该实现面向本机可信教学演示。解释器限制和语法检查无法提供容器级隔离，接收不受信任的代码前需另行部署隔离环境。

### 1. 后端编译、单测与启动

```bash
cd backend
mvn clean test                     # 跑通全 7 模块编译与集成测试（首次拉取必跑）
mvn clean install -DskipTests      # 安装内部子模块到本地 Maven 仓库
mvn -pl app-bootstrap spring-boot:run
```

- 后端监听端口：`http://localhost:8080`
- Swagger / OpenAPI 5 区块聚合文档：`http://localhost:8080/swagger-ui.html`
- 默认内置演示项目：`proj-demo-001`；默认教师上下文头：`X-Teacher-Id: teacher-demo-01`

### 2. 启动前端 AI Agent 备课工作台

```bash
cd frontend
npm install
npm run dev
```

访问 `http://localhost:5173`，采用主流三栏式 AI Agent 工作台布局（左侧上下文栏 + 中央智能体对话编排流 + 右侧实时 Artifact 画布）：
1. **左侧上下文与任务栏**：项目切换/新建、课件一键上传与 `@引用绑定`、SSE 实时解析进度与任务事件流、模型状态与 Swagger 入口
2. **中央 Agent 对话与编排流**：快捷提示词卡片、多轮对话与语音转写输入、内联结构化意图对齐卡片（含 JSON 展开与一键触发生成）、4 阶段 SSE 编排执行流水线与产物跳转卡片
3. **右侧实时画布（三模式切换）**：
   - **教案画布**：版本切换、`<iframe>` HTML 预览、稳定块级局部修订（`AI_PATCH` / `MANUAL`，含 `40901` 冲突弹窗）、一键导出 HTML/PPTX/DOCX
   - **代码沙箱**：暗色 IDE 行号断点点击、`启动/运行/单步/继续/结束` 调试控制、SSE 实时局部变量表与终端 stdout 输出
   - **知识库切片**：全量资料管理、用途标签与带页码/时间定位的证据切片查看

---

## 四、Mock 开关与并行联调机制

通过 `application.yml` / `application-local.yml` 中的开关实现全组零阻塞并行开发：

| 配置项 | 默认值 | 控制范围 | 联调切换说明 |
| --- | --- | --- | --- |
| `teacherai.mock.block1-ai` / `app.ai.mock` | `true` | 区块 1 大模型/语音适配器 | 设为 `false` 并注入 `AI_API_KEY` 切换真实云端模型 |
| `teacherai.mock.block2-rag` | `true` | 区块 2 资料管理与 RAG 检索 | 区块 2 同学在 `application-local.yml` 设为 `false` 测试真实解析检索 |
| `teacherai.mock.block3-chat` | `true` | 区块 3 对话意图与编排控制器 | 区块 3 同学在 `application-local.yml` 设为 `false` 测试真实状态机编排 |
| `teacherai.mock.block4-lesson` | `true` | 区块 4 课时版本服务、代码块查询与导出 | 区块 4 同学在 `application-local.yml` 设为 `false` 测试真实版本库与 POI 导出 |
| `teacherai.mock.block5-runtime` | `true` | 区块 5 调试会话与模拟步进内核 | 区块 5 同学在 `application-local.yml` 设为 `false` 测试受限 CPython 子进程调试 |

> **M3 全组联调关闭顺序**：严格按 **`区块 1 → 区块 2 / 4 → 区块 3 → 区块 5`** 逐一关闭 Mock 开关，每关一个即在前端走通对应链路，避免排障范围失控。

---

## 五、团队开发纪律与协作红线（全员必守）

### 红线 1：代码模块物理隔离
- 每位同学**只能在自己负责的 Maven 子模块目录**及对应的 `docs/sql/0X_*.sql` 下开发，**严禁未经同意修改他人区块代码**。
- 跨模块调用**严禁直接 `import` 他人的 `Impl`、`Controller`、`Entity` 或 `Repository`**，必须且只能通过 `common-contract` 中定义的 Java Interface 与 DTO 通信。

### 红线 2：数据库表前缀隔离
- 各模块独立建表、独立读写，严格遵守表前缀规范：`sys_`（区块 1）、`kb_`（区块 2）、`chat_`（区块 3）、`lesson_`（区块 4）、`sandbox_`（区块 5）。
- **严禁跨模块执行 SQL `JOIN` 或直接读写他人数据表**；如需读取他人数据，必须调用对方在 `common-contract` 暴露的 Java 契约接口（例如区块 5 通过 `LessonCodeQueryService` 只读获取代码块）。

### 红线 3：契约优先与 `common-contract` 变更审批
- 任何对 `common-contract`（接口签名、DTO 字段、枚举值、错误码）的新增或变更，**严禁私自直接修改并合入**。
- 必须单独提交 Pull Request，写明变更原因与影响范围，经 **组长 + 至少 1 名调用方成员 Review 通过** 后方可合入 `main`。

### 红线 4：Git 分支、提交与 PR 纪律
- **分支规范**：严禁组员直接向 `main` 分支提交或强推（`git push --force`）。全员必须从最新 `main` 拉取个人特性分支开发：
  - `feat/block1`、`feat/block2`、`feat/block3`、`feat/block4`、`feat/block5`
  - 每次开工前先同步主干：`git fetch origin && git rebase origin/main`（或 `git merge origin/main`）。
- **Commit 信息规范**（Conventional Commits）：
  - `feat(block2): 实现 PDFBox 按页解析与滑动窗口切片`
  - `fix(block4): 修复并发提交版本号 40901 冲突检测边界条件`
  - `test(block3): 补充校验失败自动修复重试单元测试`
  - `docs: 更新区块 2 建表脚本 02_kb.sql`
- **PR 合入门禁**：提 PR 前必须在本地执行 `cd backend && mvn clean test` 全部通过（涉及前端修改须同时通过 `cd frontend && npm run build`），PR 描述需附自测截图或用例结果。

### 红线 5：密钥与仓库洁净度安全规范
- **严禁将任何大模型 API Key、数据库密码、个人 Token 硬编码到代码或提交到 Git 历史**（若不慎提交，必须立即吊销密钥并通知组长处理）。
- 严禁提交本地私有配置与构建/运行时产物：`application-local.yml`、`.env`、`storage/`、`target/`、`node_modules/`、`dist/`、`.idea/`、`*.log`。
- 所有大模型提示词模板（区块 3）必须抽离到 `resources/prompts/`，严禁在 Java 业务代码中硬编码大段 Prompt；所有阻塞/异步任务（区块 2/3/4）必须使用有界线程池并接入 `TaskEventPublisher` 推送进度与异常兜底。
