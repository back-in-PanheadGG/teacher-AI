# 数据库迁移、环境变量与部署运行指南

## 一、环境前置要求

- **JDK 21 (LTS)**、`java -version`
- **Apache Maven 3.9+**、`mvn -v`
- **Node.js 24.12+ & npm**、`node -v && npm -v`
- **Python 3.10+**（可选：启用 Block 5 真实受限 Python 断点沙箱及运行 A12 评测脚本）
- **MySQL 8.0+**（可选：本地默认零依赖内置 H2 MySQL 兼容内存库；生产持久化请切 MySQL 8.0）

## 二、数据库迁移脚本执行顺序（MySQL 8.0）

在 MySQL 8.0 中建库：

```sql
CREATE DATABASE IF NOT EXISTS teacher_ai
  DEFAULT CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;
USE teacher_ai;
```

按区块顺序依次执行 8 份独立 DDL 脚本（严禁跨模块表做 SQL JOIN）：

1. `docs/sql/01_sys.sql`（Block 1：`sys_project`, `sys_async_task`, `sys_model_log`）
2. `docs/sql/02_kb.sql`（Block 2：`kb_material`, `kb_chunk`）
3. `docs/sql/03_chat.sql`（Block 3：`chat_session`, `chat_message`, `chat_intent_snapshot`, `chat_task_notice`）
4. `docs/sql/04_lesson.sql`（Block 4：`lesson_version`, `lesson_export`）
5. `docs/sql/05_sandbox.sql`（Block 5 占位，活跃调试会话常驻进程内管理）
6. `docs/sql/06_lecture.sql`（Block 6：`lecture_publication`, `lecture_script`）
7. `docs/sql/07_qa.sql`（Block 7：`qa_conversation`, `qa_turn`）
8. `docs/sql/08_learn.sql`（Block 8：`learn_session`, `learn_mastery`, `learn_quiz_attempt`）

## 三、环境变量与本地私有配置

请参考根目录 `.env.example` 与 `backend/app-bootstrap/src/main/resources/application-local.yml.example`（`application-local.yml` 已被 `.gitignore` 忽略，严禁将真实 API Key 入库）：

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `AI_BASE_URL` | `https://api.deepseek.com/v1` | DeepSeek 官方 OpenAI 兼容网关 |
| `AI_API_KEY` | 空 | DeepSeek API 密钥（与 `--teacherai.mock.block1-ai=false --app.ai.mock=false` 配合启用真模型） |
| `AI_CHAT_MODEL` | `deepseek-chat` | 默认对话、脚本生成与流式答疑模型 |
| `AI_EMBEDDING_PROVIDER` | `auto` | 无外接向量网关时自动启用本地 256 维双语确定性向量引擎 |
| `TTS_PROVIDER` | `auto` | `auto` / `openai-compatible` / `azure` / `disabled`；未配置密钥时诚实降级为浏览器 Web Speech API |
| `TTS_BASE_URL` / `TTS_API_KEY` / `TTS_MODEL` / `TTS_VOICE` | 空 | OpenAI 兼容语音合成网关配置（支持 OpenAI、CosyVoice、FishSpeech 等） |
| `AZURE_TTS_REGION` / `AZURE_TTS_KEY` | 空 | Azure 中文神经语音配置（推荐音色 `zh-CN-XiaoxiaoNeural`） |
| `DEFAULT_STUDENT_ID` | `student-demo-01` | 开发模式下默认学生身份 |
| `FANYA_ALLOWED_ORIGINS` | `http://localhost:*,http://127.0.0.1:*` | 允许嵌入泛雅平台 iframe 与跨域请求的来源白名单（逗号分隔） |
| `FANYA_SIGNING_SECRET` | 空 | 泛雅平台 HMAC-SHA256 身份验签密钥（生产建议开启） |

## 四、启动与使用方式

### 方式 1：一键演示启动（H2 + 真实资料解析 + 开箱可听演示课）

```powershell
cd frontend
npm ci
npm run demo
```

启动后自动打印前端与后端地址（默认前端 `http://127.0.0.1:15174`、后端 `http://127.0.0.1:18082`）：
- **教师备课工作台**：`http://127.0.0.1:15174/#/teacher`
- **学生选课门户**：`http://127.0.0.1:15174/#/student`
- **泛雅嵌入示例**：`http://127.0.0.1:15174/#/embed/fanya/{publicationId}?fanyaUserId=fy-stu-01&fanyaCourseId=fy-course-01`

### 方式 2：正式全链路启动（关闭 Block 2/3/4/5 Mock + 可选真 DeepSeek 与 TTS）

```powershell
# 1. 构建后端可执行包
cd backend
mvn -B package

# 2. 启动后端（如已配置 $env:AI_API_KEY，可将 block1-ai 与 app.ai.mock 也设为 false）
java -jar app-bootstrap/target/app-bootstrap-0.0.1-SNAPSHOT.jar `
  --server.address=127.0.0.1 `
  --server.port=8080 `
  --teacherai.mock.block2-rag=false `
  --teacherai.mock.block3-chat=false `
  --teacherai.mock.block4-lesson=false `
  --teacherai.mock.block5-runtime=false

# 3. 启动前端开发服务（或使用 frontend/dist 静态部署）
cd ../frontend
npm run dev
```

访问 `http://localhost:5173`（Swagger 聚合接口文档：`http://localhost:8080/swagger-ui.html`）。

## 五、测试与 A12 指标复现命令

```powershell
# 后端 11 模块全部单测 + 架构守卫 + 10 场景端到端集成测试
mvn -f backend/pom.xml -B test

# 前端全部单元测试 + Vite 生产构建
cd frontend
npm run test
npm run build

# A12 官方指标实测（105 份多学科课件解析 + 知识点识别 + 答疑延迟 + 12 人并发）
python eval/a12-benchmark/run_a12_benchmark.py --base-url http://127.0.0.1:18086 --users 12
```
