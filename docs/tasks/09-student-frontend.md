# 区块 9 任务书：学生端独立前端与教师发布协同层（`frontend/src/student/`）

## 一、模块边界与分层设计

Block 9 负责独立的学生端 AI 互动智课体验、泛雅平台/移动端嵌入适配，以及与教师备课工作台的轻量解耦衔接，**严格禁止将新增业务堆积在单个巨型 Vue 组件中**。

```text
frontend/src/
├── student/                              # Block 9 独立学生端业务域
│   ├── api/studentApi.js                 # 学生独立 Axios 实例（X-Role/X-Student-Id/泛雅头）+ Fetch SSE 流式解析 + TTS/教师发布 API
│   ├── kernel/studentRouter.js           # 零依赖 Hash/Query 路由核（#/teacher, #/student, #/student/course/:id, #/embed/fanya/:id）
│   ├── kernel/narrationEngine.js         # 纯函数游标/倍速/书签/过期状态版本号保护/8态中文标签映射
│   ├── composables/useNarrationPlayer.js # 双模语音引擎（服务端真实 TTS 分段缓存预加载 + 浏览器原生 Web Speech API 诚实降级）
│   ├── composables/useStudentSession.js  # Block 6/7/8 权威会话状态机协调器（刷新恢复、打断锁锚、流式答疑、补讲小测、精准续接）
│   ├── components/
│   │   ├── KnowledgeDirectoryPanel.vue   # 知识点目录与掌握度热力进度可视化
│   │   ├── LecturePlayerBar.vue          # AI 语音讲授吸底控制台（上/下节、暂停/继续、重讲、倍速、同步字幕、TTS 状态条）
│   │   ├── RealtimeQaDrawer.vue          # 实时文字/语音打断答疑、真实引用展示、追问快捷芯片、理解反馈、补讲卡与互动小测
│   │   └── StudentSlideStage.vue         # 课件展示舞台（随讲授自动切换；学科感知：编程课启用真实 InlineDebugLab，数学/语文绝不显示代码调试）
│   └── pages/
│       ├── StudentCatalogPage.vue        # 学生选课门户（学科/关键词筛选、继续上次学习/重新开始、多学生切换）
│       └── StudentClassroomPage.vue      # 学生 AI 互动听课室（桌面三栏 / 移动端标签页 / 泛雅 iframe 沉浸嵌入模式）
└── components/artifact/
    └── ScriptPublishView.vue             # 教师端专用「脚本预览/编辑/试听/锁定版本发布/泛雅嵌入链接」子面板
```

## 二、关键交互与工程约束

1. **教师端零破坏**：`#/` 与 `#/teacher` 默认展示原有教师三栏备课工作台；仅在 `AgentSidebar` 底栏新增“学生听课端”入口，在 `LessonCanvasView` 顶栏分段控件新增“脚本发布”子视图。
2. **双模语音与诚实降级**：
   - 自动探测 `GET /api/tts/status`；配置真实云端 TTS（OpenAI 兼容或 Azure）时启用分段音频合成、Blob 缓存与下一段预加载；
   - 未配置或不可用时明确提示“服务端 TTS 未配置，已自动降级为浏览器原生语音合成（Web Speech API）”，支持中文语音、倍速、暂停/继续/重讲、同步字幕与自动切换课件；
   - 单调递增 `playbackEpoch` 保证打断提问时瞬时取消音频与在途请求，绝不串音。
3. **响应式与无障碍（遵循 Modern Web Guidance）**：
   - 使用 CSS `@container` 容器查询与 `100dvh` 视口单位，适配高校 PC 教室、移动端（学习通）与泛雅 `<iframe>` 嵌入；
   - 使用语义化地标（`<header>`/`<nav>`/`<main>`/`<aside>`）、`aria-live="polite"` 同步字幕、`role="alert"` 错误播报与 `>=36px`（触屏 `44px`）触控目标。
4. **学科感知渲染与学生代码沙箱透传**：
   - `StudentSlideStage` 严格依据 `publication.allowCodeSandbox && blockType === 'CODE'` 渲染 `InlineDebugLab`；数学、语文等非编程课绝不出现代码调试区块；
   - `useDebugSession` 在学生路由自动通过 `studentHttp` 透传 `X-Role: STUDENT` 与 `X-Student-Id`（含 SSE 查询参数），实现编程课真实断点调试与变量观察。

## 三、自动化测试与验收标准

- **单元测试**：`frontend/test/studentKernel.test.js`（及既有 `errorClassifier.test.js`、`lessonKernel.test.js`、`workspaceState.test.js`）
- **验收命令**：
  ```powershell
  cd frontend
  npm.cmd run test
  npm.cmd run build
  ```
- **验收标准**：
  1. `node --test` 全部用例通过；
  2. `vite build` 生产构建零错误，学生端页面按需分包加载；
  3. 教师端全部既有功能（项目管理、资料解析、多轮备课、局部改写、导出、沙箱）零退化。
