# teacher-AI

Vue 3 与 Spring Boot 多模块基础项目骨架，为零业务代码的并行开发做物理隔离。

```text
teacher-AI/
├── frontend/                  # Vue 3 + Vite，空白应用
├── backend/                   # Maven 父工程（Spring Boot 4.2 / JDK 21）
│   ├── common-contract/       # 跨模块契约：DTO、枚举、接口
│   ├── block1-infra-ai/       # 基础设施与 AI 调用
│   ├── block2-knowledge-rag/  # 知识库解析、索引与检索
│   ├── block3-orchestration/  # 对话编排与状态机
│   ├── block4-lesson-export/  # 教案校验、渲染与导出
│   ├── block5-code-sandbox/   # 代码沙箱会话与运行时
│   └── app-bootstrap/         # 唯一启动入口，聚合全部 block
├── docs/                      # 开发文档
│   ├── architecture/          # 架构设计
│   ├── tasks/                 # 任务书与排期
│   └── sql/                   # 分模块建表脚本（当前仅注释占位）
└── storage/                   # 本地文件存储（运行时创建，不提交）
```

## 模块职责

| 模块 | 职责 | 表前缀 |
| --- | --- | --- |
| `common-contract` | 跨模块共享的接口、DTO 与枚举 | — |
| `block1-infra-ai` | 基础设施、AI 模型接入与异步任务 | `sys_` |
| `block2-knowledge-rag` | 知识库解析、索引、检索与向量化 | `kb_` |
| `block3-orchestration` | 对话编排、会话状态与提示词 | `chat_` |
| `block4-lesson-export` | 教案校验、模板渲染与文档导出 | `lesson_` |
| `block5-code-sandbox` | 代码沙箱会话、运行时与安全策略 | `sandbox_` |
| `app-bootstrap` | 启动入口，聚合全部 block，唯一的可执行 JAR | — |

## 环境

- Node.js 24.12+（24.x）与 npm。
- JDK 21。
- Maven 3.6.3+，建议使用 3.9.x。

前端固定使用 Vue 3.5.46、Vite 8.4.1、Vue 插件 6.1.1；后端使用 Spring Boot 4.2.0。

## 模块依赖约束

- `block1`~`block5` 只依赖 `common-contract`，**block 之间禁止互相依赖**。
- `app-bootstrap` 依赖全部 5 个 block 与 `spring-boot-starter-webmvc`，是唯一的可执行 JAR 与启动入口。
- 其余模块均为普通 JAR，保证模块间可被正常引用。

## 构建与启动后端

```bash
cd backend
mvn clean compile          # 编译全部 7 个模块
mvn clean install -DskipTests   # 首次运行前安装内部模块到本地仓库
mvn -pl app-bootstrap spring-boot:run
```

也可以直接打可执行 JAR：

```bash
mvn clean package
java -jar app-bootstrap/target/app-bootstrap-0.0.1-SNAPSHOT.jar
```

后端监听 `8080`。当前没有 Controller 或业务接口，访问根路径返回 404 属正常现象。

`app-bootstrap/src/main/resources/application.yml` 提供 `teacherai.mock.*` 各模块 Mock 开关占位，并可选导入本地私有配置 `application-local.yml`（已被忽略，不入库）。

## 启动前端

```bash
cd frontend
npm install
npm run dev
```

访问 `http://localhost:5173`。当前页面为空白，尚未添加页面或业务组件。

```bash
npm run build
npm run preview
```

前端开发服务器将 `/api` 请求代理到 `http://localhost:8080`，便于后续前后端联调。

## 开发文档

需求、架构、接口及开发说明统一放在 [docs/](docs/README.md)，建表脚本放在 `docs/sql/`。

本次只初始化模块骨架，不引入教学、AI、数据库、登录、示例页面或业务代码。

依赖版本参考 [Vue 官方发布](https://github.com/vuejs/core/releases/tag/v3.5.46)、[Vite 官方发布](https://github.com/vitejs/vite/releases/tag/v8.4.1)与 [Spring Boot 官方文档](https://docs.spring.io/spring-boot/4.2/system-requirements.html)。
