# 开发文档索引

本目录存放 `teacher-AI`（服创大赛 A12《基于泛雅平台的 AI 互动智课生成与实时问答系统》）九区块架构设计、分模块任务书、开放接口文档、部署指南及独立建表 SQL。

## 架构、接口与部署指南

- [docs/architecture/backend-architecture.md](architecture/backend-architecture.md) — 九区块物理隔离架构全景图、跨模块契约矩阵、八态学习状态机与泛雅平台集成设计
- [docs/api/smart-course-api.md](api/smart-course-api.md) — TTS、教师发布/脚本、学生选课、流式答疑、自适应学习状态机及泛雅开放接口文档
- [docs/deployment-and-env.md](deployment-and-env.md) — MySQL 8.0 迁移顺序、环境变量、DeepSeek/TTS 配置及启动验证手册
- [eval/a12-benchmark/README.md](../eval/a12-benchmark/README.md) — A12 官方指标可重复评测方案（105 份多学科课件、知识点识别、答疑耗时、12 人并发）

## 九区块独立任务书（`docs/tasks/`）

| 编号 | 区块名称 | 对应代码模块 | 数据表前缀 | 任务书文档 |
| --- | --- | --- | --- | --- |
| 01 | 基础底座、角色/泛雅鉴权、AI/TTS 适配与工作台 | `common-contract` / `block1-infra-ai` / `app-bootstrap` | `sys_` | [01-infra-ai-workbench.md](tasks/01-infra-ai-workbench.md) |
| 02 | 资料解析与本地混合 RAG 检索 | `block2-knowledge-rag` | `kb_` | [02-knowledge-rag.md](tasks/02-knowledge-rag.md) |
| 03 | 教师多轮备课意图与学科感知编排引擎 | `block3-orchestration` | `chat_` | [03-orchestration.md](tasks/03-orchestration.md) |
| 04 | 不可变课时版本快照与多格式导出 | `block4-lesson-export` | `lesson_` | [04-lesson-export.md](tasks/04-lesson-export.md) |
| 05 | 代码互动调试与受限 Python 沙箱 | `block5-code-sandbox` | `sandbox_` | [05-code-sandbox.md](tasks/05-code-sandbox.md) |
| 06 | 课程发布、结构化讲授脚本与泛雅集成 | `block6-course-lecture` | `lecture_` | [06-course-lecture.md](tasks/06-course-lecture.md) |
| 07 | 学生实时打断与多轮上下文答疑引擎 | `block7-realtime-qa` | `qa_` | [07-realtime-qa.md](tasks/07-realtime-qa.md) |
| 08 | 自适应学习状态机、理解评估与精准续接 | `block8-adaptive-learning` | `learn_` | [08-adaptive-learning.md](tasks/08-adaptive-learning.md) |
| 09 | 独立学生端 AI 智课前端与教师发布协同 | `frontend/src/student/` | — | [09-student-frontend.md](tasks/09-student-frontend.md) |

## 数据库迁移脚本（`docs/sql/`）

- [01_sys.sql](sql/01_sys.sql) — Block 1 系统基础表（`sys_project`、`sys_async_task`、`sys_model_log`）
- [02_kb.sql](sql/02_kb.sql) — Block 2 知识库与切片表（`kb_material`、`kb_chunk`）
- [03_chat.sql](sql/03_chat.sql) — Block 3 教师备课会话与意图快照表（`chat_*`）
- [04_lesson.sql](sql/04_lesson.sql) — Block 4 课时版本与导出产物表（`lesson_*`）
- [05_sandbox.sql](sql/05_sandbox.sql) — Block 5 代码沙箱占位脚本
- [06_lecture.sql](sql/06_lecture.sql) — Block 6 智课发布与讲授脚本表（`lecture_publication`、`lecture_script`）
- [07_qa.sql](sql/07_qa.sql) — Block 7 学生独立多轮答疑表（`qa_conversation`、`qa_turn`）
- [08_learn.sql](sql/08_learn.sql) — Block 8 自适应学习状态机、掌握度与测验表（`learn_session`、`learn_mastery`、`learn_quiz_attempt`）
