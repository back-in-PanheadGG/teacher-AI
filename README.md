# teacher-AI

AI 互动备课与实时智课系统（A12）—— Vue 3 + Element Plus（三栏式 AI Agent 教师备课工作台 + Block 9 独立学生听课与实时答疑端）与 Spring Boot 4.2 多模块后端（**9 区块物理隔离架构**：8 个后端业务区块 + Block 9 独立学生端）。

```text
teacher-AI/
├── .github/workflows/ci.yml   # GitHub Actions CI 门禁（后端单测 + 前端单测/构建 + Compose 校验）
├── docker-compose.yml         # 全栈容器编排（MySQL 8.0 + Java 21/Python 3 后端 + Nginx 前端）
├── docker-compose.prod.yml    # 正式生产覆盖编排（强制 prod Profile / signed 鉴权 / 禁用 Swagger 与演示账号）
├── .env.example               # 全量环境变量模板（严禁提交真实密钥的 .env）
├── frontend/                  # Vue 3 + Vite 8 + Element Plus 教师备课工作台与 Block 9 独立学生端
│   ├── Dockerfile             # Node 24 生产构建 + Nginx 1.27 SPA/SSE 反向代理
│   ├── nginx.conf             # 安全响应头、网关身份头清洗与 SSE 低延迟代理配置
│   └── src/student/           # Block 9 独立学生听课端与超星泛雅平台嵌入页
├── backend/                   # Maven 父工程（Spring Boot 4.2 / JDK 21，全 11 个 Maven 模块）
│   ├── common-contract/       # 跨模块契约：ApiResponse、ErrorCode、DTO、枚举、全区块 Java 接口
│   ├── block1-infra-ai/       # 区块 1：基础设施、角色/泛雅鉴权、SSE 任务总线、AI/ASR/TTS 适配中台（sys_）
│   ├── block2-knowledge-rag/  # 区块 2：多格式资料解析、滑动窗口切片与本地混合 RAG 检索（kb_）
│   ├── block3-orchestration/  # 区块 3：多轮对话意图状态机与学科感知教学编排（chat_）
│   ├── block4-lesson-export/  # 区块 4：不可变课时版本快照、409 冲突检测与 HTML/PPTX/DOCX 导出（lesson_）
│   ├── block5-code-sandbox/   # 区块 5：代码互动调试与受限 Python 断点沙箱（sandbox_）
│   ├── block6-course-lecture/ # 区块 6：AI 讲授脚本生成/编辑、不可变发布与泛雅集成 API（lecture_）
│   ├── block7-realtime-qa/    # 区块 7：学生实时打断、SSE 流式多轮答疑与真实证据防幻觉（qa_）
│   ├── block8-adaptive-learning/ # 区块 8：8 态自适应学习状态机、理解度评估与精准续接（learn_）
│   └── app-bootstrap/         # 唯一启动入口，聚合全部 8 个后端区块、架构守卫与 OpenAPI 文档
├── docs/                      # 架构、API、任务书与数据库迁移脚本
│   ├── tasks/                 # 01~09 九区块任务书
│   ├── architecture/          # 九区块架构全景图（backend-architecture.md）
│   ├── api/                   # 开放接口文档（smart-course-api.md）
│   ├── deployment-and-env.md  # 数据库迁移、Docker 全栈与正式生产部署指南
│   └── sql/                   # 8 份分模块建表脚本（01_sys.sql ~ 08_learn.sql）
├── eval/a12-benchmark/        # A12 实时问答准确率与证据命中率自动化评测脚本
└── storage/                   # 本地文件与临时存储（运行时自动创建，不入库）
```

---

## 一、模块职责与分工

| 模块 | 职责 | 数据表前缀 | 任务书 |
| --- | --- | --- | --- |
| `common-contract` | 跨模块共享的接口、DTO、错误码、角色/TTS/讲授/答疑/学习状态机契约 | — | [01](docs/tasks/01-infra-ai-workbench.md) |
| `block1-infra-ai` | 基础底座、角色/泛雅鉴权、SSE 任务总线、DeepSeek/OpenAI 运行时配置与语音适配层 | `sys_` | [01](docs/tasks/01-infra-ai-workbench.md) |
| `block2-knowledge-rag` | 资料上传、多格式异步解析、切片与向量检索 | `kb_` | [02](docs/tasks/02-knowledge-rag.md) |
| `block3-orchestration` | 教师多轮备课对话、结构化意图提取与学科感知教学编排 | `chat_` | [03](docs/tasks/03-orchestration.md) |
| `block4-lesson-export` | 不可变版本快照、409 冲突检测、HTML/PPTX/DOCX 导出与只读快照查询 | `lesson_` | [04](docs/tasks/04-lesson-export.md) |
| `block5-code-sandbox` | 统一调试协议、Python 断点沙箱、安全熔断与学生发布态权限校验 | `sandbox_` | [05](docs/tasks/05-code-sandbox.md) |
| `block6-course-lecture` | 结构化 AI 讲授脚本生成/编辑、不可变版本发布、学生选课与泛雅集成 API | `lecture_` | [06](docs/tasks/06-course-lecture.md) |
| `block7-realtime-qa` | 学生实时打断、SSE 流式多轮答疑、真实证据防幻觉与跨学生隔离 | `qa_` | [07](docs/tasks/07-realtime-qa.md) |
| `block8-adaptive-learning` | 8 态自适应学习状态机、理解度评估、补讲小测、精准续接与掌握度持久化 | `learn_` | [08](docs/tasks/08-adaptive-learning.md) |
| `frontend/src/student` | Block 9 独立学生端（选课门户、语音讲授听课室、实时打断答疑、泛雅嵌入页） | — | [09](docs/tasks/09-student-frontend.md) |
| `app-bootstrap` | 启动入口，聚合全部 8 个后端区块、架构守卫与 OpenAPI 文档 | — | [01](docs/tasks/01-infra-ai-workbench.md) |

> 详细文档：[九区块架构文档](docs/architecture/backend-architecture.md) · [开放接口文档](docs/api/smart-course-api.md) · [数据库迁移与部署指南](docs/deployment-and-env.md) · [环境变量示例](.env.example) · [A12 评测方案](eval/a12-benchmark/README.md)

---

## 二、开发环境配置（全员统一）

### 2.1 必备软件与版本锁定

| 工具 / 运行时 | 推荐版本 | 适用范围 | 验证命令 |
| --- | --- | --- | --- |
| **JDK** | **21 (LTS)**（严禁低于 21） | 全员后端 | `java -version` |
| **Apache Maven** | **3.9.x** | 全员后端 | `mvn -v` |
| **Node.js & npm** | **24.12+**（Docker 镜像锁定 `node:24-alpine`） | 前端 / 全链路联调 | `node -v && npm -v` |
| **Git** | 2.40+ | 全员 | `git --version` |
| **MySQL**（可选） | **8.0+** | Docker / 生产持久化（本地开发内置 H2 内存库与 `persist` 文件库） | `mysql --version` |
| **Python 3**（可选） | **3.10+** | 区块 5 受限 CPython 子进程调试 & A12 评测 | `python --version` |
| **Docker**（可选） | 24+ / Compose v2+ | 全栈容器一键启动与 MySQL 8.0 初始化 | `docker compose version` |

### 2.2 核心框架版本与编码注意事项（重要）

- **后端框架**：Spring Boot **4.2.0**（Spring Framework 7.1 + Jakarta EE 11）+ SpringDoc OpenAPI **3.2.1**。
- **Jackson 3 包名提醒**：Spring Boot 4 默认注入 **Jackson 3**，业务代码中注入 `ObjectMapper`、`JsonNode` 请导入 `tools.jackson.databind.*`；注解（如 `@JsonProperty`）仍使用 `com.fasterxml.jackson.annotation.*`。
- **Web 测试依赖**：Spring Boot 4 中 `MockMvc` / `@AutoConfigureMockMvc` 位于 `spring-boot-starter-webmvc-test`。
- **子模块按需加依赖**：各业务区块请在**自己的子模块 `pom.xml`** 中按需引入专属依赖，严禁跨区块 import 他人内部实现。
- **前端框架**：Vue **3.5.46** + Vite **8.4.1** + Element Plus + KaTeX + Axios。

### 2.3 本地私有配置与教师端 API 设置

项目默认零外部依赖即可直接启动（内置 H2 MySQL 兼容内存库 + Mock 开关开启）。

如需切换 **真实大模型 API** 或 **本地 MySQL 8.0**，请复制模板文件创建本地私有配置（**已被 `.gitignore` 忽略，绝不可入库**）：

```bash
cp backend/app-bootstrap/src/main/resources/application-local.yml.example \
   backend/app-bootstrap/src/main/resources/application-local.yml
```

1. **云端模型 API Key 注入（任选其一，严禁硬编码到代码或提交 `.env`）**：
   - 方式 A：在 `application-local.yml` 或进程环境变量中配置 `AI_BASE_URL`、`AI_API_KEY`、`AI_CHAT_MODEL`。
   - 方式 B（仅限非 `prod` 环境）：启动后在教师端工作台左下角点击 **「API 设置」**，选择 **DeepSeek 官方** 或 **OpenAI 接口** 填写密钥并实时热生效（持久化至 `${STORAGE_ROOT}/config/ai-runtime-settings.json`，POSIX 权限 `0700`/`0600`）。
   - **生产环境锁定策略**：在 `prod` Profile 下，`app.ai.runtime-config.mutable` **强制为 `false`**，后端忽略磁盘上的 `ai-runtime-settings.json`，`PUT /api/system/ai-config` 与 `POST /api/system/ai-config/test` 返回 `403 FORBIDDEN`，前端自动展示只读态；非 `prod` 环境也可通过 `app.ai.runtime-config.admin-teacher-ids` 限定管理员教师白名单。切换供应商或修改 Base URL 时必须重新填写 API Key，严禁跨端点复用旧密钥，且严格阻断 SSRF 内网探测与 3xx 重定向。
2. **切换本地 MySQL 8.0**：
   - 在 MySQL 中建库 `CREATE DATABASE teacher_ai DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;`
   - 按顺序依次执行 8 份建表脚本：`docs/sql/01_sys.sql` ~ `docs/sql/08_learn.sql`。

---

## 三、快速启动与验收

### 方式 1：Docker Compose 全栈一键启动（推荐）

先复制 `.env.example` 为 `.env` 并填写强口令（`MYSQL_ROOT_PASSWORD`、`SPRING_DATASOURCE_PASSWORD` 及 `AI_API_KEY`）：

```bash
cp .env.example .env

# 1) 本地全栈联调（docker Profile：MySQL 8.0 自动初始化 01_sys.sql ~ 08_learn.sql + Java 21 + Python 3 沙箱 + Nginx 前端）
docker compose config --quiet
docker compose up -d --build

# 2) 正式生产部署（叠加 docker-compose.prod.yml：强制 prod Profile、signed 鉴权、关闭 Swagger 与前端演示回退、锁定运行时 API 修改）
docker compose -f docker-compose.yml -f docker-compose.prod.yml config --quiet
docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build
```

- 前端入口：`http://127.0.0.1:5173`（Nginx 反代 `/api/` 并清洗客户端伪造网关头）
- 后端探活：`http://127.0.0.1:8080/api/system/health`

### 方式 2：本地一键演示

在 `frontend` 目录执行 `npm ci` 安装依赖，然后执行 `npm run demo`。启动器会构建并启动后端和工作台，默认使用前端端口 `15174`、后端端口 `18082`，并打印可打开的地址。

### 方式 3：后端与前端分别启动

```bash
# 后端全 11 模块编译、架构守卫与单测
mvn -f backend/pom.xml -B test
mvn -f backend/pom.xml -pl app-bootstrap spring-boot:run

# 前端单测、开发服务与生产构建
cd frontend
npm ci
npm test
npm run dev
npm run build
```

- 后端监听端口：`http://localhost:8080`
- Swagger / OpenAPI 聚合文档：`http://localhost:8080/swagger-ui.html`（`prod` Profile 默认关闭）
- 默认内置演示项目：`proj-demo-001`（仅非 `prod` 演示模式）

---

## 四、Mock 开关与并行联调机制

通过 `application.yml` / `application-local.yml` 中的开关实现零阻塞并行开发（`docker`、`persist`、`prod` Profile 均默认关闭全部业务 Mock）：

| 配置项 | 默认值（dev） | 控制范围 | 联调切换说明 |
| --- | --- | --- | --- |
| `teacherai.mock.block1-ai` / `app.ai.mock` | `true` | 区块 1 大模型/语音适配器 | 设为 `false` 并注入 `AI_API_KEY` 切换真实云端模型 |
| `teacherai.mock.block2-rag` | `true` | 区块 2 资料管理与 RAG 检索 | 设为 `false` 启用真实解析与混合检索 |
| `teacherai.mock.block3-chat` | `true` | 区块 3 对话意图与编排控制器 | 设为 `false` 启用真实状态机编排 |
| `teacherai.mock.block4-lesson` | `true` | 区块 4 课时版本服务、代码块查询与导出 | 设为 `false` 启用真实版本库与 POI 导出 |
| `teacherai.mock.block5-runtime` | `true` | 区块 5 调试会话与受限 Python 沙箱 | 设为 `false` 启用受限 CPython 子进程调试 |

---

## 五、团队开发纪律与协作红线（全员必守）

### 红线 1：九区块物理隔离
- 8 个后端业务区块（`block1`~`block8`）与前端 Block 9 独立学生端严格按边界组织；跨后端区块调用**严禁直接 `import` 其它区块内部类**，必须且只能通过 `common-contract` 中定义的 Java 接口与 DTO 通信（由 `ArchitectureGuardrailTest` 自动守卫）。

### 红线 2：数据库表前缀隔离
- 各模块独立建表、独立读写，严格遵守 8 份 SQL 脚本与表前缀规范：`sys_`（Block 1）、`kb_`（Block 2）、`chat_`（Block 3）、`lesson_`（Block 4）、`sandbox_`（Block 5）、`lecture_`（Block 6）、`qa_`（Block 7）、`learn_`（Block 8）。
- **严禁跨模块执行 SQL `JOIN` 或直接读写他人数据表**。

### 红线 3：契约优先与 PR 门禁
- 任何对 `common-contract` 的变更须评审后合入；提 PR 前须确保 `mvn -f backend/pom.xml -B test`、`cd frontend && npm ci && npm test && npm run build` 及 `docker compose config --quiet` 全部通过（CI 自动校验）。

### 红线 4：密钥与仓库洁净度安全规范
- **严禁将任何大模型 API Key、数据库密码、签名密钥硬编码到代码或提交到 Git 历史**。
- 严禁提交本地私有配置与构建/运行时产物：`application-local.yml`、`.env`、`storage/`、`target/`、`node_modules/`、`dist/`、`.idea/`、`*.log`。
