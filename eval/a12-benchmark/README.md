# A12 性能、准确率与并发评测方案

本目录提供可重复执行的 A12 官方指标评测工具，不编造任何数据，所有结果均基于真实 HTTP 请求、真实 Block 2 文档解析与真实数据库/状态机执行得出。

## 评测内容

1. **105 份多学科课件解析样本集（文科 35 + 理科 35 + 工科 35）**：自动生成真实 `.docx` / `.pptx` / `.md` 课件与 `ground_truth.json` 标注，逐份上传至 Block 2 真实解析与向量索引流水线，统计单份解析响应时间（Min / P50 / P95 / Max）。
2. **知识点识别准确率**：对照 105 份课件的 315 个标注知识点，统计真实切片与标题提取覆盖率（目标 ≥ 80%）。
3. **实时答疑响应时间与引用忠实度**：在已发布的二分查找课程中执行多轮问答与超纲问题测试，统计端到端延迟（目标 ≤ 5s）与“证据不足不伪造来源”检查；报告中明确区分本地确定性模式与真实 DeepSeek API 模式。
4. **开放接口与异步集成验证**：核验 `/v3/api-docs`、`/api/fanya/capabilities`（目标 ≥ 10 个）与 `/api/fanya/courses/{id}/script-async` 异步任务链路。
5. **12 人并发访问压测**：12 个独立学生线程并发走完「选课 → 启动学习 → 播放 → 打断 → 答疑 → 评估补讲 → 小测 → 续接 → 刷新恢复」全流程（目标 ≥ 10 人并发）。

## 复现步骤

### 1. 启动后端服务（关闭 Block 2/3/4 Mock）

```powershell
cd backend
mvn -B -DskipTests package
java -jar app-bootstrap/target/app-bootstrap-0.0.1-SNAPSHOT.jar `
  --server.port=18086 `
  --server.address=127.0.0.1 `
  --teacherai.mock.block2-rag=false `
  --teacherai.mock.block3-chat=false `
  --teacherai.mock.block4-lesson=false
```

如需实测 **真实 DeepSeek 云端 API 答案准确率**，先注入环境变量并追加 `--teacherai.mock.block1-ai=false --app.ai.mock=false`：

```powershell
$env:AI_API_KEY="sk-your-deepseek-key"
$env:AI_BASE_URL="https://api.deepseek.com/v1"
$env:AI_CHAT_MODEL="deepseek-chat"
```

### 2. 运行评测脚本

```powershell
python eval/a12-benchmark/run_a12_benchmark.py --base-url http://127.0.0.1:18086 --users 12
```

脚本执行完毕将在当前目录生成 `latest-report.json` 与 `latest-report.md`。
