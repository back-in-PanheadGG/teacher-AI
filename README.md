# teacher-AI

AI 互动备课系统 —— Vue 3 + Element Plus 与 Spring Boot 4.2 多模块项目（5 区块物理隔离架构）。

```text
teacher-AI/
├── frontend/                  # Vue 3 + Vite + Element Plus 极简备课工作台（4 核心 Tab）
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
│   ├── architecture/          # 架构设计
│   └── sql/                   # 分模块建表脚本（01_sys.sql 已就绪）
└── storage/                   # 本地文件与临时音频存储（运行时创建，不提交）
```

## 模块职责与分工

| 模块 | 职责 | 表前缀 | 任务书 |
| --- | --- | --- | --- |
| `common-contract` | 跨模块共享的接口、DTO、错误码与统一返回体 | — | [01](docs/tasks/01-infra-ai-workbench.md) |
| `block1-infra-ai` | 基础底座、项目权限、SSE 任务总线、大模型/语音适配（组长） | `sys_` | [01](docs/tasks/01-infra-ai-workbench.md) |
| `block2-knowledge-rag` | 资料上传、多格式异步解析、切片与向量检索 | `kb_` | [02](docs/tasks/02-knowledge-rag.md) |
| `block3-orchestration` | 多轮对话、结构化意图提取与教学编排闭环 | `chat_` | [03](docs/tasks/03-orchestration.md) |
| `block4-lesson-export` | 不可变版本快照、409 冲突检测、HTML/PPTX/DOCX 导出 | `lesson_` | [04](docs/tasks/04-lesson-export.md) |
| `block5-code-sandbox` | 统一调试协议、Python 断点沙箱与安全熔断 | `sandbox_` | [05](docs/tasks/05-code-sandbox.md) |
| `app-bootstrap` | 启动入口，聚合全部 block，唯一可执行 JAR | — | [01](docs/tasks/01-infra-ai-workbench.md) |

## 环境要求

- JDK 21、Maven 3.9+
- Node.js 24.12+ 与 npm

## 快速启动与验收

### 1. 构建、测试与启动后端

```bash
cd backend
mvn clean test
mvn clean install -DskipTests
mvn -pl app-bootstrap spring-boot:run
```

- 默认端口：`http://localhost:8080`
- Swagger / OpenAPI 聚合文档：`http://localhost:8080/swagger-ui.html`（按 5 个区块分组展示）
- 默认内置演示项目 `proj-demo-001` 与默认教师头 `X-Teacher-Id: teacher-demo-01`
- 默认开启全链路 Mock 模式（`app.ai.mock=true`、`teacherai.mock.*=true`），无需 API Key 与外部数据库即可直接全流程联调。

### 2. 切换真实大模型 API Key / MySQL 8.0

复制 `backend/app-bootstrap/src/main/resources/application-local.yml.example` 为 `application-local.yml`（已被 `.gitignore` 忽略，**严禁提交 API Key 至 Git**），或通过环境变量注入：

```bash
AI_BASE_URL=https://api.deepseek.com/v1
AI_API_KEY=sk-xxxx
AI_CHAT_MODEL=deepseek-chat
```

并将 `app.ai.mock` 设为 `false`。各区块开发完成后，在 `application.yml` 中将对应 `teacherai.mock.*` 置为 `false` 即可无缝切换为真实实现。

### 3. 启动 AI Agent 备课工作台

```bash
cd frontend
npm install
npm run dev
```

访问 `http://localhost:5173`，采用主流三栏式 AI Agent 工作台布局（左侧上下文栏 + 中央智能体对话编排流 + 右侧实时 Artifact 画布）：
1. **左侧上下文与任务栏**：项目切换/新建、课件一键上传与 `@引用绑定`、SSE 实时解析进度与任务事件流、模型状态与 Swagger 入口
2. **中央 Agent 对话与编排流**：快捷提示词卡片、多轮对话与语音转写输入、内联结构化意图对齐卡片（含 JSON 展开与一键触发生成）、4 阶段 SSE 编排执行流水线与产物跳转卡片
3. **右侧实时画布（三模式切换）**：
   - **教案画布**：版本切换、`<iframe>` HTML 预览、稳定块级局部修订（`AI_PATCH` / `MANUAL`，含 40901 冲突弹窗）、一键导出 HTML/PPTX/DOCX
   - **代码沙箱**：暗色 IDE 行号断点点击、`启动/运行/单步/继续/结束` 调试控制、SSE 实时局部变量表与终端 stdout 输出
   - **知识库切片**：全量资料管理、用途标签与带页码/时间定位的证据切片查看
