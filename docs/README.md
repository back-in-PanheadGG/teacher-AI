# 开发文档索引

本目录存放 `teacher-AI` 项目的分工任务书、架构设计与分模块建表 SQL。

## 分模块任务书（`docs/tasks/`）

| 编号 | 区块名称 | 对应代码模块 | 数据表前缀 | 任务书文档 |
| --- | --- | --- | --- | --- |
| 01 | 基础底座、AI 适配中台与极简备课工作台（组长） | `common-contract` / `block1-infra-ai` / `app-bootstrap` / `frontend` | `sys_` | [01-infra-ai-workbench.md](tasks/01-infra-ai-workbench.md) |
| 02 | 资料解析与本地知识检索（Knowledge & RAG） | `block2-knowledge-rag` | `kb_` | [02-knowledge-rag.md](tasks/02-knowledge-rag.md) |
| 03 | 对话意图与教学编排引擎（Orchestration） | `block3-orchestration` | `chat_` | [03-orchestration.md](tasks/03-orchestration.md) |
| 04 | 课时版本管理与渲染导出（Version & Export） | `block4-lesson-export` | `lesson_` | [04-lesson-export.md](tasks/04-lesson-export.md) |
| 05 | 代码互动与受限运行沙箱（Code Sandbox） | `block5-code-sandbox` | `sandbox_` | [05-code-sandbox.md](tasks/05-code-sandbox.md) |

## 数据库脚本（`docs/sql/`）

- [01_sys.sql](sql/01_sys.sql) — 区块 1 系统基础表（`sys_project`、`sys_async_task`、`sys_model_log`）
- [02_kb.sql](sql/02_kb.sql) — 区块 2 知识库表占位（`kb_`）
- [03_chat.sql](sql/03_chat.sql) — 区块 3 对话编排表占位（`chat_`）
- [04_lesson.sql](sql/04_lesson.sql) — 区块 4 课时版本与导出表占位（`lesson_`）
- [05_sandbox.sql](sql/05_sandbox.sql) — 区块 5 代码沙箱表占位（`sandbox_`）
