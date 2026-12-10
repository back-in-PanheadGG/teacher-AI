<template>
  <el-row :gutter="16">
    <el-col :span="14">
      <el-card shadow="never">
        <template #header>
          <div class="header-row">
            <span>多轮备课对话（会话 ID: {{ sessionId || '未创建' }}）</span>
            <div style="display: flex; gap: 8px">
              <el-select
                v-model="boundMaterialIds"
                multiple
                collapse-tags
                placeholder="绑定参考资料（可选）"
                style="width: 220px"
                size="small"
              >
                <el-option
                  v-for="m in materials"
                  :key="m.materialId"
                  :label="m.fileName"
                  :value="m.materialId"
                />
              </el-select>
              <el-button size="small" @click="initSession">新建会话</el-button>
            </div>
          </div>
        </template>

        <div class="chat-box">
          <el-empty v-if="messages.length === 0" description="请输入备课需求，或点击下方“上传语音转写”" :image-size="60" />
          <div v-for="m in messages" :key="m.msgId" class="msg-item">
            <el-tag :type="m.role === 'USER' ? 'primary' : 'success'" size="small" style="margin-right: 8px">
              {{ m.role === 'USER' ? '教师' : 'AI 编排助教' }}
            </el-tag>
            <el-tag v-if="m.inputType === 'VOICE_TRANSCRIPT'" type="warning" size="small" style="margin-right: 8px">
              语音转写
            </el-tag>
            <span class="msg-text">{{ m.content }}</span>
          </div>
        </div>

        <div style="margin-top: 12px">
          <el-input
            v-model="inputText"
            type="textarea"
            :rows="3"
            placeholder="例如：帮我备一节大二计算机专业的数据结构单链表课，45分钟，重点讲结点定义、插入与删除，带Python代码演示"
          />
          <div class="action-row">
            <el-upload
              :show-file-list="false"
              :http-request="handleAudioUpload"
              accept=".mp3,.wav,.webm,.m4a,.ogg"
            >
              <el-button :loading="transcribing">上传语音转写</el-button>
            </el-upload>
            <el-button type="primary" :loading="sending" @click="sendChat">发送消息</el-button>
          </div>
        </div>
      </el-card>
    </el-col>

    <el-col :span="10">
      <el-card shadow="never">
        <template #header>
          <div class="header-row">
            <span>结构化教学意图（只读）</span>
            <el-tag :type="canGenerate ? 'success' : 'warning'">
              {{ sessionStatus }}
            </el-tag>
          </div>
        </template>

        <div v-if="missingFields.length > 0" style="margin-bottom: 10px">
          待补齐必填项：
          <el-tag v-for="f in missingFields" :key="f" type="danger" size="small" style="margin-right: 6px">
            {{ f }}
          </el-tag>
        </div>

        <pre class="json-viewer">{{ formattedIntent }}</pre>

        <el-button
          type="primary"
          size="large"
          style="width: 100%; margin-top: 12px"
          :disabled="!canGenerate || generating"
          :loading="generating"
          @click="triggerGenerate"
        >
          {{ canGenerate ? '确认生成课时（意图已就绪）' : '请先在左侧补齐教学意图' }}
        </el-button>

        <div v-if="generateTask" style="margin-top: 16px">
          <div style="margin-bottom: 6px; font-size: 13px">
            编排进度：{{ generateTask.message }}
          </div>
          <el-progress
            :percentage="generateTask.progress || 0"
            :status="generateTask.status === 'SUCCEEDED' ? 'success' : generateTask.status === 'FAILED' ? 'exception' : undefined"
          />
        </div>
      </el-card>
    </el-col>
  </el-row>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { audioApi, chatApi } from '../api/endpoints'

const props = defineProps({
  projectId: { type: String, required: true },
  materials: { type: Array, default: () => [] },
  latestTaskEvent: { type: Object, default: null },
})

const emit = defineEmits(['lesson-generated'])

const sessionId = ref('')
const sessionStatus = ref('COLLECTING')
const messages = ref([])
const intent = ref(null)
const missingFields = ref([])
const canGenerate = ref(false)
const boundMaterialIds = ref([])

const inputText = ref('')
const lastInputType = ref('TEXT')
const sending = ref(false)
const transcribing = ref(false)
const generating = ref(false)
const generateTask = ref(null)

const formattedIntent = computed(() =>
  intent.value ? JSON.stringify(intent.value, null, 2) : '{\n  "tip": "发送首条消息后自动提取结构化教学意图"\n}',
)

async function initSession() {
  if (!props.projectId) return
  const dto = await chatApi.createSession(props.projectId)
  sessionId.value = dto.sessionId
  sessionStatus.value = dto.status
  intent.value = dto.activeIntent
  missingFields.value = dto.activeIntent?.missingFields || []
  canGenerate.value = missingFields.value.length === 0
  messages.value = []
  generateTask.value = null
}

async function handleAudioUpload({ file }) {
  transcribing.value = true
  try {
    const res = await audioApi.transcribe(file)
    inputText.value = res.text || ''
    lastInputType.value = 'VOICE_TRANSCRIPT'
    ElMessage.success(`语音转写完成（时长 ${res.durationSec ?? 0}s），已填入对话框`)
  } finally {
    transcribing.value = false
  }
}

async function sendChat() {
  if (!inputText.value.trim()) {
    ElMessage.warning('请先输入备课内容')
    return
  }
  if (!sessionId.value) {
    await initSession()
  }
  sending.value = true
  try {
    const reply = await chatApi.sendMessage(sessionId.value, {
      content: inputText.value.trim(),
      inputType: lastInputType.value,
      boundMaterialIds: boundMaterialIds.value,
    })
    inputText.value = ''
    lastInputType.value = 'TEXT'
    intent.value = reply.intent
    missingFields.value = reply.missingFields || []
    canGenerate.value = Boolean(reply.canGenerate)
    sessionStatus.value = reply.sessionStatus || 'COLLECTING'
    const history = await chatApi.getMessages(sessionId.value)
    messages.value = history.messages || []
  } finally {
    sending.value = false
  }
}

async function triggerGenerate() {
  if (!sessionId.value) return
  generating.value = true
  try {
    const res = await chatApi.generate(sessionId.value)
    sessionStatus.value = 'GENERATING'
    generateTask.value = {
      taskId: res.taskId,
      status: 'PENDING',
      progress: 5,
      message: `已触发异步编排任务 ${res.taskId}`,
    }
    ElMessage.success('已启动异步课时生成，请关注实时进度')
  } catch {
    generating.value = false
  }
}

watch(
  () => props.projectId,
  () => {
    initSession()
  },
  { immediate: true },
)

watch(
  () => props.latestTaskEvent,
  (evt) => {
    if (!evt || evt.projectId !== props.projectId || evt.taskType !== 'GENERATE') return
    generateTask.value = evt
    if (evt.status === 'SUCCEEDED') {
      generating.value = false
      sessionStatus.value = 'COMPLETED'
      ElMessage.success('新课时版本生成完成，已为您切换至预览区')
      emit('lesson-generated', evt.payload)
    } else if (evt.status === 'FAILED') {
      generating.value = false
      sessionStatus.value = 'READY_TO_GENERATE'
    }
  },
)
</script>

<style scoped>
.header-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.chat-box {
  height: 320px;
  overflow-y: auto;
  border: 1px solid #ebeef5;
  border-radius: 4px;
  padding: 12px;
  background: #fafafa;
}
.msg-item {
  margin-bottom: 10px;
  line-height: 1.6;
}
.msg-text {
  white-space: pre-wrap;
}
.action-row {
  display: flex;
  justify-content: space-between;
  margin-top: 10px;
}
.json-viewer {
  background: #f5f7fa;
  border: 1px solid #e4e7ed;
  border-radius: 4px;
  padding: 10px;
  max-height: 260px;
  overflow: auto;
  font-size: 12px;
  margin: 0;
}
</style>
