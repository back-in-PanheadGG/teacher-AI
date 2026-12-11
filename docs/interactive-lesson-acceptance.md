# 交互课程验收记录

| 门禁 | 已验证 | 合入或验收条件 |
| --- | --- | --- |
| 1 契约 | 独立 PR [#11](https://github.com/back-in-PanheadGG/teacher-AI/pull/11)。保留旧构造器，Jackson 3 测试覆盖旧 JSON 和新版嵌套字段。关闭 Block 1 Mock 后，由本地 OpenAI 兼容响应桩返回课时，实测候选记录可以反序列化并提交为版本。 | 调用方评审通过后合入。真实云端模型需要部署环境配置。 |
| 2 资料 | Block 2 的 22 项测试通过。关闭 Block 2 Mock，浏览器上传文本经过实际解析，切片状态为 `READY`，定位为「第 1-2 行」。解析器测试也覆盖「第 1 页」和「00:00-00:06」。 | 已通过。 |
| 3 版本与导出 | 浏览器验证了 `40901`，刷新版本后可以重试。Mock HTML 导出与原始预览内容一致，下载的 HTML 可断网打开。交互课程页可打印，讲义包含未作答自测的解析和术语释义。 | 关闭 Block 4 Mock 后启动缺少 `LessonVersionService`。正式质量闸门、离线交互 HTML 和真实 PPTX、DOCX 待 Block 4 接入。当前 Mock HTML 为静态页面。 |
| 4 编排 | 使用 Block 3 Mock 走通开课向导、意图确认和版本生成。Block 1 的演示候选包含自测、推荐断点、代码变体和术语。 | 关闭 Block 3 Mock 后 OpenAPI 无会话路由。正式提示词、证据绑定和质量校验自愈待 Block 3 接入。 |
| 5 调试 | Chrome 实测本课代码及通过 `customCode` 传入的变体都能启动 Mock 调试，命中断点、单步、显示变量变化，并在退出投屏时保留暂停位置。 | 关闭 Block 5 Mock 后 OpenAPI 无沙箱会话路由。真实 Python 执行、超时反馈和正式持久化边界待验证。 |
| 6 全链路 | 真实资料解析配合 Mock 编排、版本和调试，走通上传、开课、课程阅读、自测、修订及导出。引用抽屉另外用生成快照响应注入已上传的真实切片 ID，读到定位与正文。Chrome 验证浅色、暗色和窄屏。 | 全部关闭 Mock 的联调仍需 Block 3、4、5 的正式实现及可用模型配置。 |

## 验证命令

```powershell
cd backend
mvn -B clean test
mvn -B clean verify
mvn -B test -pl block2-knowledge-rag,block3-orchestration,block4-lesson-export,block5-code-sandbox -am

cd ../frontend
npm test
npm run build
```

全库后端测试和前端测试通过。Block 3、4、5 的 Maven 子模块可编译，当前没有各自的测试用例。Vite 生产构建通过，报告了主包体积提示。

## 演示问题复验

- `npm run demo` 从空闲端口启动，并在重复执行时返回同一演示地址。
- 将浏览器调试订阅延迟一秒，首次运行仍显示第 10 行断点与 Watch。完成内置模拟轨迹时，基准输出 60，覆盖变体输出 30。
- 上传并解析文本后重新编排，课时引用可直接打开该资料切片，展示定位与正文。旧版课时只有引用编号时，兜底质量提示显示引用待校验。
- 向导填写「二叉树基础」、9 分钟并关闭实验，生成对应标题的纯讲义快照。
