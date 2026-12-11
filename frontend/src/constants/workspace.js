export const DEFAULT_TEACHER_ID = 'teacher-demo-01'
export const SWAGGER_URL = 'http://localhost:8080/swagger-ui.html'
export const MAX_TASK_EVENTS = 20
export const MATERIAL_ACCEPT = '.pdf,.pptx,.docx,.txt,.md,.mp3,.wav,.mp4'
export const AUDIO_ACCEPT = '.mp3,.wav,.webm,.m4a,.ogg'
export const USAGE_TAG_OPTIONS = ['主教材', '参考课件', '实验指导', '课堂视频']
export const EXPORT_FORMATS = ['HTML', 'PPTX', 'DOCX']

export const STARTER_PROMPTS = [
  {
    title: '完整一轮直达生成',
    badge: '完整备课',
    desc: '从课程目标到互动示例，一次给出完整需求。',
    text: '帮我备一节大二计算机专业的数据结构单链表课，课时45分钟，重点讲解单链表结点定义、插入与删除操作，并附带一个Python互动代码示例。',
  },
  {
    title: '体验多轮意图追问',
    badge: '对话探索',
    desc: '从二叉树遍历出发，通过追问明确授课目标。',
    text: '帮我备一节数据结构二叉树遍历的课',
  },
  {
    title: '基于课件梳理重难点',
    badge: '课件研读',
    desc: '结合已有资料，组织线性表对比与课堂调试。',
    text: '面向本科大二学生，准备45分钟线性表对比专题课，重点讲解数组与链表的复杂度差异，并设计课堂代码调试环节。',
  },
]

export const PIPELINE_STEPS = [
  { pct: 20, label: 'RAG 证据检索' },
  { pct: 50, label: '教学规则生成' },
  { pct: 75, label: '契约校验自愈' },
  { pct: 100, label: '渲染不可变版本' },
]

export const SESSION_STATUS_META = {
  COLLECTING: { label: '意图收集中', tone: 'warning' },
  READY_TO_GENERATE: { label: '意图已就绪', tone: 'success' },
  GENERATING: { label: 'Agent 编排中', tone: 'accent' },
  COMPLETED: { label: '课时已生成', tone: 'success' },
}
