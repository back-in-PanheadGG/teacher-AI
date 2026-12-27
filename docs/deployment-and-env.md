# 数据库迁移、环境变量与部署运行指南

## 一、环境前置要求

- **JDK 21 (LTS)**、`java -version`
- **Apache Maven 3.9+**、`mvn -v`
- **Node.js 24.12+ & npm**、`node -v && npm -v`
- **Python 3.10+**（可选：启用 Block 5 真实受限 Python 断点沙箱及运行 A12 评测脚本）
- **MySQL 8.0+ / Docker Compose**（正式生产持久化必需；本地快速持久化可使用 `persist` 文件型 H2 Profile）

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

请参考根目录 `.env.example` 与 `backend/app-bootstrap/src/main/resources/application-local.yml.example`（`.env` 与 `application-local.yml` 已被 `.gitignore` 忽略，严禁将真实 API Key 或数据库口令入库）：

> **重要区别**：根目录 `.env` 文件会被 **Docker Compose** 自动读取，但 **Spring Boot Java 进程不会自动加载 `.env`**！启动 Spring Boot 前必须在当前终端会话注入进程环境变量，或使用私有 `application-local.yml`。

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `AI_BASE_URL` | `https://api.deepseek.com/v1` | DeepSeek 官方 OpenAI 兼容网关（自动兼容宿主机 `LLM_B_BASE_URL`） |
| `AI_API_KEY` | 空 | DeepSeek API 密钥（自动回退读取宿主机 `LLM_B_API_KEY`；`prod` Profile 必填且禁止占位符） |
| `AI_CHAT_MODEL` | `deepseek-chat` | 默认对话、脚本生成与流式答疑模型 |
| `AI_RUNTIME_CONFIG_MUTABLE` | `true`（`prod` 强制 `false`） | 是否允许通过 `/api/system/ai-config` 运行时修改全局大模型配置；`prod` Profile 锁定只读并忽略磁盘持久化文件 |
| `AI_RUNTIME_CONFIG_ADMIN_TEACHER_IDS` | 空 | 可选管理员教师 ID 白名单（逗号分隔）；非空时仅白名单内教师可修改或测试全站大模型配置，其他教师返回 `403` |
| `AI_RUNTIME_CONFIG_ALLOW_INSECURE_LOCAL_URL` | `false` | 仅限本机测试/模拟开启 `http://127.0.0.1` 回环地址；默认与 `prod` 模式严格禁用 |
| `AI_EMBEDDING_PROVIDER` | `auto` | 无外接向量网关时自动启用本地 256 维双语确定性向量引擎 |
| `ASR_PROVIDER` / `ASR_BASE_URL` / `ASR_API_KEY` / `ASR_MODEL` | `auto` / 空 / 空 / `whisper-1` | 独立语音转写网关（与 DeepSeek 对话完全解耦；非本地地址缺少 `ASR_API_KEY` 时报告不可用） |
| `TTS_PROVIDER` | `auto` | `auto` / `openai-compatible` / `azure` / `disabled`；本阶段设为 `disabled` 启用浏览器原生 Web Speech API |
| `MYSQL_BIND_ADDR` / `MYSQL_PORT` | `127.0.0.1` / `3306` | Docker MySQL 监听地址与端口（默认仅绑定本机回环地址，防止公网暴露） |
| `MYSQL_ROOT_PASSWORD` / `MYSQL_DATABASE` | 无默认 / `teacher_ai` | Docker MySQL 8.0 初始化必填 root 强口令（缺失时 Compose 直接报错拒绝启动） |
| `SPRING_DATASOURCE_URL` / `USERNAME` / `PASSWORD` | 见 Profile | Docker Compose 与 Spring Boot **共用** `SPRING_DATASOURCE_USERNAME` 与 `SPRING_DATASOURCE_PASSWORD`，严禁使用公开默认弱口令 |
| `AUTH_MODE` | `demo`（`prod` 默认 `signed`） | `demo`（仅开发演示）/ `signed`（HMAC-SHA256 签名令牌或泛雅签名）/ `trusted-gateway`（可信反向代理网关） |
| `AUTH_SIGNING_SECRET` / `FANYA_SIGNING_SECRET` | 空 | `signed` 模式必填（≥16 位随机强密钥），用于校验 Bearer `v1.*` 签名令牌与泛雅 HMAC-SHA256 签名 |
| `TRUSTED_GATEWAY_SECRET` / `TRUSTED_GATEWAY_IPS` | 空 | `trusted-gateway` 模式必填（≥16 位网关共享密钥与可选来源 IP 白名单）；网关必须清洗客户端伪造的身份头并阻断外部直连后端端口 |
| `FANYA_ALLOWED_ORIGINS` | `http://localhost:*,http://127.0.0.1:*` | 允许嵌入泛雅平台 iframe 与跨域请求的来源白名单（逗号分隔） |

## 四、启动与使用方式

### 方式 1：一键演示启动（本地开发演示模式）

```powershell
cd frontend
npm ci
npm run demo
```

### 方式 2：本地文件持久化启动（无需 Docker/MySQL，重启后数据保留）

```powershell
mvn -f backend/pom.xml -B package -DskipTests
$env:TTS_PROVIDER = "disabled"
# 如需接入真实 DeepSeek，请注入 $env:AI_API_KEY；若仅本地离线验证，可附加 --app.ai.mock=true --teacherai.mock.block1-ai=true
java -jar backend/app-bootstrap/target/app-bootstrap-0.0.1-SNAPSHOT.jar --spring.profiles.active=persist
```

### 方式 3：Docker Compose 全栈联调启动（`docker` Profile，含 MySQL 8.0 + 后端 + Nginx 前端）

`docker` Profile（`application-docker.yml`）自动连接同栈 `mysql:3306`，启用全部真实业务区块与容器内 `python3` 沙箱，并将上传课件与运行时配置持久化至命名卷 `/app/storage`：

```powershell
# 1. 复制 .env.example 为本地未跟踪 .env，并填写 MYSQL_ROOT_PASSWORD、SPRING_DATASOURCE_PASSWORD、AI_API_KEY
#    注意：如需在本地演示免签名切换教师账号，请在 .env 中显式设置 VITE_ALLOW_DEMO_AUTH=true（默认为 false）
docker compose config --quiet
docker compose up -d --build
docker compose ps
```

- 前端工作台与学生端：`http://127.0.0.1:5173`（Nginx 自动添加 `X-Content-Type-Options` / `Referrer-Policy` / `Permissions-Policy` 安全头，并在 `/api/` 反代中清洗客户端伪造的 `X-Gateway-Auth` / `X-Auth-User` / `X-Auth-Role`）
- 后端探活：`http://127.0.0.1:8080/api/system/health`

### 方式 4：正式生产持久化部署（`docker-compose.prod.yml` 或宿主机 `--spring.profiles.active=prod`）

> **生产切换清单（必检）**：
> 1. 使用 `docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build`（或在宿主机启动 `--spring.profiles.active=prod`），严禁将 `SWAGGER_ENABLED=true`、`AUTH_MODE=demo` 或 `VITE_ALLOW_DEMO_AUTH=true` 带入生产；
> 2. 必须配置真实且非占位符的 `AI_API_KEY`、强数据库口令 `MYSQL_ROOT_PASSWORD` / `SPRING_DATASOURCE_PASSWORD`、以及 ≥32 位 `AUTH_SIGNING_SECRET` / `FANYA_SIGNING_SECRET`（或 `trusted-gateway` 密钥）；
> 3. 正式生产模式下 `app.ai.runtime-config.mutable` 强制锁定为 `false`，服务端忽略磁盘上的 `ai-runtime-settings.json`，确保生产环境以受控环境变量/密钥管理为唯一可信来源；
> 4. `docker-compose.yml` 已移除对 `AUTH_MODE` / `SWAGGER_ENABLED` / `ALLOW_DEMO_FALLBACK` / `REQUIRE_AUTH_HEADER` / `SEED_DEMO_PROJECT` 的演示硬覆盖，即便仅切换 `SPRING_PROFILES_ACTIVE=prod` 也会自动应用 `application-prod.yml` 的安全默认值。
>
> **首次空卷初始化 vs 已有数据卷**：
> - `docker-entrypoint-initdb.d`（即 `docs/sql/01_sys.sql` ~ `08_learn.sql`）和 `MYSQL_PASSWORD` **仅在数据卷为空的首次初始化时执行**；
> - 若已有旧数据卷，更改环境变量不会自动修改旧库密码，须在 MySQL 中执行 `ALTER USER 'teacher_ai'@'%' IDENTIFIED BY '<new_password>'; FLUSH PRIVILEGES;` 进行轮换；
> - 严禁随意删除生产数据卷（`docker compose down -v` 会清空持久化数据）。

在 **Windows PowerShell** 中先统一设置环境变量，再启动 Docker MySQL 与后端：

```powershell
# 1. 先在当前会话注入统一凭据（也可同步写入本地未跟踪的 .env 供 Docker Compose 读取）
$env:MYSQL_BIND_ADDR = "127.0.0.1"
$env:MYSQL_PORT = "3306"
$env:MYSQL_DATABASE = "teacher_ai"
$env:MYSQL_ROOT_PASSWORD = "<请替换为至少16位随机强口令>"
$env:SPRING_DATASOURCE_USERNAME = "teacher_ai"
$env:SPRING_DATASOURCE_PASSWORD = "<请替换为至少16位随机强口令>"
$env:SPRING_DATASOURCE_URL = "jdbc:mysql://127.0.0.1:3306/teacher_ai?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true"
$env:JPA_DDL_AUTO = "validate"

# 2. 校验 Compose 配置并启动持久化 MySQL 8.0（首次空卷自动按序执行 01_sys.sql ~ 08_learn.sql）
docker compose config --quiet
docker compose up -d mysql
docker compose ps

# 3. 配置大模型、语音降级与正式身份签名密钥（严禁泄露或提交）
$env:AI_BASE_URL = "https://api.deepseek.com/v1"
$env:AI_API_KEY = "<请替换为真实 DeepSeek API Key>"
$env:TTS_PROVIDER = "disabled"
$env:AUTH_MODE = "signed"
$env:AUTH_SIGNING_SECRET = "<请替换为至少32位随机签名密钥>"
$env:FANYA_SIGNING_SECRET = "<请替换为至少32位泛雅平台签名密钥>"

# 4. 启动后端正式生产包（StartupConfigValidator 会自动校验非内存库、无 Mock、强密钥与身份模式）
java -jar backend/app-bootstrap/target/app-bootstrap-0.0.1-SNAPSHOT.jar --spring.profiles.active=prod
```

若使用 `AUTH_MODE=trusted-gateway` 部署，反向代理（Nginx / 校园认证网关）必须满足：
1. 后端端口仅监听 `127.0.0.1` 或内网安全组，**禁止客户端绕过网关直连后端**；
2. 代理层先清除客户端传入的 `X-Gateway-Auth`、`X-Auth-User`、`X-Auth-Role`、`X-Teacher-Id`、`X-Student-Id`、`X-Role`、`X-Fanya-*`；
3. 由网关鉴权后统一注入 `X-Gateway-Auth: $TRUSTED_GATEWAY_SECRET`、`X-Auth-User`、`X-Auth-Role`。

### 服务健康探活与 `/api/system/ai-config` 安全边界

- `GET /api/system/health`：免鉴权探活端点，检查数据库连接（区分持久化/内存库）、存储目录可写性、AI/TTS/ASR 配置、认证模式及 Mock 状态。
- `GET /api/audio/status`：查询独立云端 ASR 语音转写配置与可用状态（与实际调用共享校验逻辑）。
- `GET /api/tts/status`：查询云端 TTS 配置、实时可用性与降级原因。
- `GET / PUT /api/system/ai-config` 与 `POST /api/system/ai-config/test`（仅教师角色可访问，学生访问一律返回 `403`）：
  - **写权限与生产锁定**：`prod` Profile 强制 `app.ai.runtime-config.mutable=false`，修改与测试接口返回 `403 FORBIDDEN`，`GET` 返回 `mutable: false` 供前端展示只读态，且启动时忽略磁盘 `ai-runtime-settings.json`；非 `prod` 环境支持通过 `app.ai.runtime-config.admin-teacher-ids` 限定管理员教师白名单。
  - **防密钥外泄与占位符拦截**：切换供应商或修改 Base URL 且未显式提供新 `apiKey` 时直接返回 `400`，绝不把旧端点密钥发往新地址；禁止写入 `replace-with` / `your-key` / `sk-your-` 等占位符；`prod` 模式禁止 `clearApiKey=true`。
  - **SSRF 与重定向防护**：默认仅允许 `https://` 公网地址，对 DNS 解析的全部 IP 拦截回环、内网（`10/8`、`172.16/12`、`192.168/16`）、链路本地/云元数据（`169.254.169.254`）、组播、IPv6 ULA（`fc00::/7`）及 `localhost`/`*.local`/`*.internal`/Docker 无点短主机名；测试客户端强制 `Redirect.NEVER` 且脱敏网络异常信息。
  - **并发与落盘安全**：通过不可变快照 `EffectiveChatEndpoint` 原子发布 `(provider, baseUrl, apiKey, chatModel)` 消除并发撕裂读；POSIX 文件系统自动以 `0700` 目录与 `0600` 文件权限落盘。

### 全栈 Docker Compose

默认使用 prod、签名身份和 Node 24 构建，关闭演示账号、演示项目及 Swagger。先按上文设置数据库口令、模型密钥与签名密钥，再执行以下命令。教师和学生须通过学校登录系统提供的有效身份进入。前端的演示开关在构建时生效，改变后要重新构建镜像。

```powershell
docker compose config --quiet
docker compose up -d --build --wait
docker compose ps
```

本地演示请使用方式 1。正式部署请保存数据库及 storage 卷。直接启动宿主机 JAR 时要按方式 3 单独设置生产参数。

## 五、测试与 A12 指标复现命令

详见 [A12 验收步骤](../eval/a12-benchmark/README.md)。验收实例需要额外开启 OpenAPI，生产实例保持关闭。


```powershell
# 后端全量单测 + 架构守卫 + 交付验收集成测试
mvn -f backend/pom.xml -B test

# 前端全部单元测试 + Vite 生产构建
cd frontend
npm test
npm run build
```
