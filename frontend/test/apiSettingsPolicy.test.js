import test from 'node:test'
import assert from 'node:assert/strict'
import {
  ENDPOINT_CHANGE_KEY_REQUIRED_MESSAGE,
  LOCKED_READONLY_MESSAGE,
  evaluateApiSettingsState,
  hasEndpointChanged,
  normalizeAiBaseUrl,
  validateApiSettingsAction,
} from '../src/utils/apiSettingsPolicy.js'

test('apiSettingsPolicy: switching provider or modifying baseUrl requires a new API key and never reuses old key', () => {
  const saved = {
    provider: 'deepseek',
    baseUrl: 'https://api.deepseek.com/v1',
  }
  const meta = {
    hasApiKey: true,
    maskedApiKey: 'sk-12****9999',
    mutable: true,
    readOnlyReason: '',
  }

  // 1. Same endpoint (including bare DeepSeek host normalized to /v1) allows reusing stored key
  const sameEndpointForm = {
    provider: 'deepseek',
    baseUrl: 'https://api.deepseek.com',
    chatModel: 'deepseek-reasoner',
    apiKey: '',
    clearApiKey: false,
  }
  assert.equal(normalizeAiBaseUrl('deepseek', 'https://api.deepseek.com'), 'https://api.deepseek.com/v1')
  assert.equal(hasEndpointChanged(sameEndpointForm, saved), false)
  const sameState = evaluateApiSettingsState(sameEndpointForm, meta, saved)
  assert.equal(sameState.canReuseStoredKey, true)
  assert.equal(sameState.requiresNewApiKey, false)
  assert.equal(validateApiSettingsAction('test', sameEndpointForm, meta, saved).ok, true)
  assert.equal(validateApiSettingsAction('save', sameEndpointForm, meta, saved).ok, true)

  // 2. Switching provider deepseek -> openai without typing new API key MUST block both test and save
  const switchedProviderForm = {
    provider: 'openai',
    baseUrl: 'https://api.openai.com/v1',
    chatModel: 'gpt-4o-mini',
    apiKey: '',
    clearApiKey: false,
  }
  const switchedState = evaluateApiSettingsState(switchedProviderForm, meta, saved)
  assert.equal(switchedState.endpointChanged, true)
  assert.equal(switchedState.canReuseStoredKey, false)
  assert.equal(switchedState.requiresNewApiKey, true)
  assert.equal(switchedState.canTest, false)
  assert.equal(switchedState.canSave, false)

  const testBlocked = validateApiSettingsAction('test', switchedProviderForm, meta, saved)
  assert.equal(testBlocked.ok, false)
  assert.equal(testBlocked.reason, ENDPOINT_CHANGE_KEY_REQUIRED_MESSAGE)

  const saveBlocked = validateApiSettingsAction('save', switchedProviderForm, meta, saved)
  assert.equal(saveBlocked.ok, false)
  assert.equal(saveBlocked.reason, ENDPOINT_CHANGE_KEY_REQUIRED_MESSAGE)

  // 3. Modifying baseUrl under same provider (openai) without typing new API key MUST block both test and save
  const savedOpenAi = { provider: 'openai', baseUrl: 'https://api.openai.com/v1' }
  const changedUrlForm = {
    provider: 'openai',
    baseUrl: 'https://gateway.example.org/v1',
    chatModel: 'gpt-4o-mini',
    apiKey: '   ',
    clearApiKey: false,
  }
  const changedUrlState = evaluateApiSettingsState(changedUrlForm, meta, savedOpenAi)
  assert.equal(changedUrlState.endpointChanged, true)
  assert.equal(changedUrlState.canReuseStoredKey, false)
  assert.equal(validateApiSettingsAction('test', changedUrlForm, meta, savedOpenAi).ok, false)
  assert.equal(validateApiSettingsAction('save', changedUrlForm, meta, savedOpenAi).ok, false)

  // 4. Typing a new API key after switching endpoint unblocks test and save
  const withNewKeyForm = { ...changedUrlForm, apiKey: 'sk-new-gateway-key-5678' }
  const withNewKeyState = evaluateApiSettingsState(withNewKeyForm, meta, savedOpenAi)
  assert.equal(withNewKeyState.canTest, true)
  assert.equal(withNewKeyState.canSave, true)
  assert.equal(validateApiSettingsAction('test', withNewKeyForm, meta, savedOpenAi).ok, true)
  assert.equal(validateApiSettingsAction('save', withNewKeyForm, meta, savedOpenAi).ok, true)
})

test('apiSettingsPolicy: read-only mutable=false state disables test and save actions with explicit lock reason', () => {
  const saved = {
    provider: 'deepseek',
    baseUrl: 'https://api.deepseek.com/v1',
  }
  const prodLockedMeta = {
    hasApiKey: true,
    maskedApiKey: 'sk-pr****5678',
    mutable: false,
    readOnlyReason: LOCKED_READONLY_MESSAGE,
  }
  const formWithKey = {
    provider: 'deepseek',
    baseUrl: 'https://api.deepseek.com/v1',
    chatModel: 'deepseek-chat',
    apiKey: 'sk-attempted-override-9999',
    clearApiKey: false,
  }

  const state = evaluateApiSettingsState(formWithKey, prodLockedMeta, saved)
  assert.equal(state.mutable, false)
  assert.equal(state.canTest, false)
  assert.equal(state.canSave, false)
  assert.equal(state.readOnlyReason, LOCKED_READONLY_MESSAGE)

  const testCheck = validateApiSettingsAction('test', formWithKey, prodLockedMeta, saved)
  assert.equal(testCheck.ok, false)
  assert.equal(testCheck.reason, LOCKED_READONLY_MESSAGE)

  const saveCheck = validateApiSettingsAction('save', formWithKey, prodLockedMeta, saved)
  assert.equal(saveCheck.ok, false)
  assert.equal(saveCheck.reason, LOCKED_READONLY_MESSAGE)
})
