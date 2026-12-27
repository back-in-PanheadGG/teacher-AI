<template>
  <el-dialog
    :model-value="modelValue"
    title="教师端设置 · 大模型 API 配置"
    width="min(540px, calc(100vw - 32px))"
    class="api-settings-dialog"
    @update:model-value="$emit('update:modelValue', $event)"
  >
    <div v-loading="loading" class="api-settings-body">
      <div v-if="!policyState.mutable" class="settings-notice danger">
        {{ policyState.readOnlyReason }}
      </div>
      <div v-else-if="configMeta.aiMock" class="settings-notice warning">
        当前后端以 Mock 演示模式启动（<code>app.ai.mock=true</code>）。保存的配置会持久化到服务端，切换至 <code>persist</code> / <code>docker</code> 真实模式后即刻生效。
      </div>
      <div v-else class="settings-notice info">
        首期仅适配 <strong>DeepSeek 官方</strong> 与 <strong>OpenAI 接口</strong>，保存后实时热生效并持久化（无需重启服务）。
      </div>

      <el-form label-position="top" :model="form" @submit.prevent="handleSave">
        <el-form-item label="接口类型">
          <el-segmented
            v-model="form.provider"
            :options="providerOptions"
            :disabled="!policyState.mutable"
            block
            style="width: 100%"
            @change="handleProviderChange"
          />
          <p class="field-hint">{{ activeProviderMeta.hint }}</p>
        </el-form-item>

        <el-form-item label="API Base URL" required>
          <el-input
            v-model="form.baseUrl"
            :disabled="!policyState.mutable || activeProviderMeta.lockBaseUrl"
            :placeholder="activeProviderMeta.defaultBaseUrl"
          />
        </el-form-item>

        <el-form-item label="对话与备课模型" required>
          <el-select
            v-model="form.chatModel"
            :disabled="!policyState.mutable"
            filterable
            allow-create
            default-first-option
            placeholder="选择或输入模型名称"
            style="width: 100%"
          >
            <el-option
              v-for="model in activeProviderMeta.presetModels"
              :key="model"
              :label="model"
              :value="model"
            />
          </el-select>
        </el-form-item>

        <el-form-item label="API Key" :required="policyState.requiresNewApiKey">
          <div class="key-status-row">
            <span
              class="key-status"
              :data-configured="policyState.canReuseStoredKey"
              :data-warning="policyState.requiresNewApiKey"
            >
              <template v-if="!policyState.mutable">
                <template v-if="configMeta.hasApiKey">已由服务端配置：<code>{{ configMeta.maskedApiKey }}</code>（只读）</template>
                <template v-else>服务端尚未配置 API Key（只读）</template>
              </template>
              <template v-else-if="form.clearApiKey">保存时将清除当前已存密钥</template>
              <template v-else-if="policyState.endpointChanged">
                已切换接口类型或修改 Base URL，请填写新接口对应的 API Key（绝不沿用旧端点密钥）
              </template>
              <template v-else-if="configMeta.hasApiKey">
                已配置：<code>{{ configMeta.maskedApiKey }}</code>（未改地址时留空保存可沿用原密钥）
              </template>
              <template v-else>尚未配置 API Key</template>
            </span>
            <el-button
              v-if="policyState.mutable && configMeta.hasApiKey && !policyState.endpointChanged"
              link
              size="small"
              :type="form.clearApiKey ? 'primary' : 'danger'"
              @click="toggleClearKey"
            >
              {{ form.clearApiKey ? '撤销清除' : '清除已存密钥' }}
            </el-button>
          </div>
          <el-input
            v-model="form.apiKey"
            type="password"
            show-password
            autocomplete="new-password"
            :disabled="!policyState.mutable || form.clearApiKey"
            :placeholder="apiKeyPlaceholder"
          />
        </el-form-item>
      </el-form>

      <div v-if="testResult" class="test-result" :data-ok="testResult.ok">
        <div class="test-result-head">
          <strong>{{ testResult.ok ? '连通性测试通过' : '连通性测试失败' }}</strong>
          <span class="mono">{{ testResult.latencyMs }} ms{{ testResult.httpStatus ? ` · HTTP ${testResult.httpStatus}` : '' }}</span>
        </div>
        <p>{{ testResult.message }}</p>
      </div>
    </div>

    <template #footer>
      <div class="dialog-footer">
        <el-button
          :loading="testing"
          :disabled="loading || saving || !policyState.mutable || form.clearApiKey"
          @click="handleTest"
        >
          测试连通性
        </el-button>
        <div class="dialog-footer-right">
          <el-button @click="$emit('update:modelValue', false)">{{ policyState.mutable ? '取消' : '关闭' }}</el-button>
          <el-button
            type="primary"
            :loading="saving"
            :disabled="loading || !policyState.mutable"
            @click="handleSave"
          >
            保存并生效
          </el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { systemApi } from '../api/endpoints'
import { evaluateApiSettingsState, validateApiSettingsAction } from '../utils/apiSettingsPolicy'

const DEFAULT_PROVIDERS = [
  {
    id: 'deepseek',
    label: 'DeepSeek 官方',
    defaultBaseUrl: 'https://api.deepseek.com/v1',
    lockBaseUrl: true,
    defaultModel: 'deepseek-chat',
    presetModels: ['deepseek-chat', 'deepseek-reasoner'],
    hint: '仅允许 DeepSeek 官方接口（https://api.deepseek.com/v1）',
  },
  {
    id: 'openai',
    label: 'OpenAI 接口',
    defaultBaseUrl: 'https://api.openai.com/v1',
    lockBaseUrl: false,
    defaultModel: 'gpt-4o-mini',
    presetModels: ['gpt-4o-mini', 'gpt-4o', 'gpt-4.1-mini', 'gpt-4.1'],
    hint: '默认使用 OpenAI 官方地址，也可填写 OpenAI 兼容协议 HTTPS 接口地址',
  },
]

const props = defineProps({
  modelValue: { type: Boolean, default: false },
})

const emit = defineEmits(['update:modelValue', 'saved'])

const loading = ref(false)
const saving = ref(false)
const testing = ref(false)
const testResult = ref(null)
const providers = ref(DEFAULT_PROVIDERS)

const configMeta = reactive({
  hasApiKey: false,
  maskedApiKey: '',
  aiMock: false,
  source: 'environment',
  mutable: true,
  readOnlyReason: '',
})

const savedEndpoint = reactive({
  provider: 'deepseek',
  baseUrl: 'https://api.deepseek.com/v1',
})

const form = reactive({
  provider: 'deepseek',
  baseUrl: 'https://api.deepseek.com/v1',
  chatModel: 'deepseek-chat',
  apiKey: '',
  clearApiKey: false,
})

const providerOptions = computed(() =>
  providers.value.map((p) => ({ label: p.label, value: p.id })),
)

const activeProviderMeta = computed(() =>
  providers.value.find((p) => p.id === form.provider) || DEFAULT_PROVIDERS[0],
)

const policyState = computed(() => evaluateApiSettingsState(form, configMeta, savedEndpoint))

const apiKeyPlaceholder = computed(() => {
  if (!policyState.value.mutable) return '当前处于只读模式，不可修改 API Key'
  if (policyState.value.endpointChanged) return '请填写新接口对应的 API Key（切换地址后不会沿用旧密钥）'
  if (configMeta.hasApiKey) return '输入新 API Key 以覆盖（留空则保持不变）'
  return '请输入 sk-... 密钥'
})

function applyConfigView(data) {
  if (!data) return
  if (Array.isArray(data.supportedProviders) && data.supportedProviders.length) {
    providers.value = data.supportedProviders
  }
  configMeta.hasApiKey = Boolean(data.hasApiKey)
  configMeta.maskedApiKey = data.maskedApiKey || ''
  configMeta.aiMock = Boolean(data.aiMock)
  configMeta.source = data.source || 'environment'
  configMeta.mutable = data.mutable !== false
  configMeta.readOnlyReason = data.readOnlyReason || ''

  const resolvedProvider = data.provider === 'openai' ? 'openai' : 'deepseek'
  const meta = providers.value.find((p) => p.id === resolvedProvider) || DEFAULT_PROVIDERS[0]
  const resolvedBaseUrl = data.baseUrl || meta.defaultBaseUrl

  savedEndpoint.provider = resolvedProvider
  savedEndpoint.baseUrl = resolvedBaseUrl

  form.provider = resolvedProvider
  form.baseUrl = resolvedBaseUrl
  form.chatModel = data.chatModel || meta.defaultModel
  form.apiKey = ''
  form.clearApiKey = false
}

async function loadConfig() {
  loading.value = true
  testResult.value = null
  try {
    const data = await systemApi.getAiConfig()
    applyConfigView(data)
  } catch (error) {
    ElMessage.error(error?.userMessage || error?.message || '读取模型 API 配置失败')
  } finally {
    loading.value = false
  }
}

function handleProviderChange(nextProvider) {
  testResult.value = null
  form.clearApiKey = false
  const meta = providers.value.find((p) => p.id === nextProvider) || DEFAULT_PROVIDERS[0]
  form.baseUrl = meta.defaultBaseUrl
  if (!meta.presetModels.includes(form.chatModel)) {
    form.chatModel = meta.defaultModel
  }
}

function toggleClearKey() {
  if (!policyState.value.mutable) return
  form.clearApiKey = !form.clearApiKey
  if (form.clearApiKey) {
    form.apiKey = ''
  }
  testResult.value = null
}

function buildPayload() {
  return {
    provider: form.provider,
    baseUrl: form.baseUrl.trim(),
    chatModel: form.chatModel.trim(),
    apiKey: form.apiKey.trim() || null,
    clearApiKey: form.clearApiKey,
  }
}

async function handleTest() {
  const check = validateApiSettingsAction('test', form, configMeta, savedEndpoint)
  if (!check.ok) {
    ElMessage.warning(check.reason)
    return
  }
  testing.value = true
  testResult.value = null
  try {
    testResult.value = await systemApi.testAiConfig({
      provider: form.provider,
      baseUrl: form.baseUrl.trim(),
      chatModel: form.chatModel.trim(),
      apiKey: form.apiKey.trim() || null,
    })
  } catch (error) {
    testResult.value = {
      ok: false,
      latencyMs: 0,
      httpStatus: error?.response?.status || 0,
      message: error?.userMessage || error?.message || '连通性测试失败',
    }
  } finally {
    testing.value = false
  }
}

async function handleSave() {
  const check = validateApiSettingsAction('save', form, configMeta, savedEndpoint)
  if (!check.ok) {
    ElMessage.warning(check.reason)
    return
  }
  saving.value = true
  try {
    const updated = await systemApi.updateAiConfig(buildPayload())
    applyConfigView(updated)
    ElMessage.success(updated.aiMock ? '模型 API 配置已保存（切换真实模式后生效）' : '模型 API 配置已保存并立即生效')
    emit('saved', updated)
    emit('update:modelValue', false)
  } catch (error) {
    ElMessage.error(error?.userMessage || error?.message || '保存模型 API 配置失败')
  } finally {
    saving.value = false
  }
}

watch(() => props.modelValue, (open) => {
  if (open) void loadConfig()
})
</script>

<style scoped>
.api-settings-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.settings-notice {
  padding: 10px 12px;
  border-radius: 8px;
  font-size: 12.5px;
  line-height: 1.5;
  border: 1px solid var(--border-subtle);
  background: var(--bg-elevated, rgba(128, 128, 128, 0.08));
  color: var(--text-secondary);
}

.settings-notice.warning {
  border-color: rgba(230, 162, 60, 0.45);
  background: rgba(230, 162, 60, 0.1);
}

.settings-notice.danger {
  border-color: rgba(239, 68, 68, 0.45);
  background: rgba(239, 68, 68, 0.1);
  color: var(--text-primary);
}

.field-hint {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--text-muted);
  line-height: 1.4;
}

.key-status-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
  margin-bottom: 6px;
}

.key-status {
  font-size: 12px;
  color: var(--text-muted);
}

.key-status[data-configured="true"] {
  color: var(--accent, #10b981);
}

.key-status[data-warning="true"] {
  color: #d97706;
}

.test-result {
  padding: 10px 12px;
  border-radius: 8px;
  font-size: 12.5px;
  border: 1px solid var(--border-subtle);
}

.test-result[data-ok="true"] {
  border-color: rgba(16, 185, 129, 0.45);
  background: rgba(16, 185, 129, 0.1);
}

.test-result[data-ok="false"] {
  border-color: rgba(239, 68, 68, 0.45);
  background: rgba(239, 68, 68, 0.1);
}

.test-result-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 4px;
}

.test-result p {
  margin: 0;
  color: var(--text-secondary);
}

.dialog-footer {
  display: flex;
  justify-content: space-between;
  align-items: center;
  width: 100%;
}

.dialog-footer-right {
  display: flex;
  gap: 8px;
}
</style>
