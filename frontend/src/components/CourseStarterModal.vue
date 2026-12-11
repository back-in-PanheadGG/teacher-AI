<template>
  <el-dialog v-model="visible" title="新课向导" width="min(550px, calc(100vw - 28px))"
    :close-on-click-modal="!busy" :close-on-press-escape="!busy" :show-close="!busy" align-center>
    <form :id="formId" class="course-starter" @submit.prevent="submit">
      <label>
        <span>课题与主题</span>
        <input v-model="draft.topic" required placeholder="例如：单链表插入时的指针赋值顺序" />
      </label>
      <fieldset>
        <legend>授课对象与学生起点</legend>
        <label><span>授课对象</span><input v-model="draft.targetAudience" required placeholder="例如：大二计算机专业学生" /></label>
        <label><span>学生起点</span><input v-model="draft.priorKnowledge" placeholder="例如：能读懂 Python 类和对象" /></label>
      </fieldset>
      <label>
        <span>课堂最痛易错点</span>
        <textarea v-model="draft.painPoint" rows="2" placeholder="例如：覆盖指针后丢失原后继" />
      </label>
      <fieldset>
        <legend>时间与成果</legend>
        <label><span>课时时长（分钟）</span><input v-model="draft.durationMinutes" type="number" min="1" step="1" required /></label>
        <label><span>学完能做什么</span><input v-model="draft.expectedOutcome" placeholder="例如：通过单步调试验证两种写法" /></label>
      </fieldset>
      <label class="experiment-setting">
        <input v-model="draft.needCodeDemo" type="checkbox" role="switch" />
        <span>安排 Python 断点调试与单变量对照</span>
      </label>
      <p v-if="error" role="alert">{{ error }}</p>
    </form>
    <template #footer>
      <el-button :disabled="busy" @click="visible = false">取消</el-button>
      <el-button type="primary" native-type="submit" :form="formId" :loading="busy"
        :disabled="!draft.topic.trim() || !draft.targetAudience.trim()">开始备课</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { reactive, ref, useId, watch } from 'vue'
import { buildCourseStarterInstruction } from '../kernel/courseStarter'

const visible = defineModel({ type: Boolean })
const props = defineProps({ busy: Boolean, projectId: String })
const emit = defineEmits(['start'])
const formId = useId()
const error = ref('')
const blankDraft = () => ({
  topic: '', targetAudience: '', priorKnowledge: '', painPoint: '', durationMinutes: 45, expectedOutcome: '', needCodeDemo: false,
})
const draft = reactive(blankDraft())
watch(() => props.projectId, () => {
  Object.assign(draft, blankDraft())
  error.value = ''
})

function submit() {
  if (props.busy) return
  const instruction = buildCourseStarterInstruction(draft)
  if (instruction) {
    error.value = ''
    emit('start', instruction)
  } else {
    error.value = '请填写课题、授课对象和有效的课时时长。'
  }
}
</script>

<style scoped>
.course-starter, .course-starter fieldset, .course-starter label { display: grid; gap: 8px; }
.course-starter { gap: 13px; }
.course-starter label > span, .course-starter legend { font-weight: 600; }
.course-starter fieldset { margin: 0; padding: 8px 10px 10px; border: 1px solid var(--border-subtle); border-radius: 9px; }
.course-starter :is(input:not([type="checkbox"]), textarea) {
  width: 100%;
  padding: 7px 9px;
  border-radius: 8px;
  border: 1px solid var(--border-strong);
  background: var(--bg-canvas);
  color: var(--text-primary);
  font: inherit;
}
.course-starter textarea { resize: vertical; }
.course-starter label.experiment-setting { display: flex; align-items: center; }
.experiment-setting input { accent-color: var(--accent); }
.course-starter [role="alert"] { margin: 0; color: var(--danger); }
</style>
