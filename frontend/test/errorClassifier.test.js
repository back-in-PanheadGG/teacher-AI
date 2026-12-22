import assert from 'node:assert/strict'
import { test } from 'node:test'
import { classifyHttpError } from '../src/api/errorClassifier.js'

test('B5: classifies offline and network errors distinctly and never disguises them as HTTP 500', () => {
  const offline = classifyHttpError({ message: 'Network Error', code: 'ERR_NETWORK' }, false)
  assert.equal(offline.category, 'OFFLINE')
  assert.equal(offline.status, null)
  assert.doesNotMatch(offline.title, /500/)

  const unreachable = classifyHttpError({ message: 'Network Error', code: 'ERR_NETWORK' }, true)
  assert.equal(unreachable.category, 'NETWORK')
  assert.equal(unreachable.status, null)
  assert.doesNotMatch(unreachable.title, /500/)

  const timeout = classifyHttpError({ message: 'timeout of 60000ms exceeded', code: 'ECONNABORTED' }, true)
  assert.equal(timeout.category, 'TIMEOUT')
  assert.doesNotMatch(timeout.title, /500/)

  const canceled = classifyHttpError({ message: 'canceled', code: 'ERR_CANCELED' }, true)
  assert.equal(canceled.category, 'CANCELED')
  assert.equal(canceled.silent, true)
})

test('B5: classifies real HTTP 500, 409 conflict, and 40301 business errors accurately', () => {
  const server = classifyHttpError({
    response: { status: 500, data: { code: 50000, message: '数据库连接异常', traceId: 'tr-1' } },
  }, true)
  assert.equal(server.category, 'SERVER')
  assert.equal(server.title, '服务端异常 (500)')
  assert.equal(server.traceId, 'tr-1')

  const conflict = classifyHttpError({
    response: { status: 409, data: { code: 40901, message: '基准版本已过期' } },
  }, true)
  assert.equal(conflict.category, 'CONFLICT')

  const sandboxBlocked = classifyHttpError({
    response: { status: 403, data: { code: 40301, message: '第 1 行使用了不支持的语法 [Import]' } },
  }, true)
  assert.equal(sandboxBlocked.category, 'BUSINESS')
  assert.equal(sandboxBlocked.code, 40301)
  assert.match(sandboxBlocked.message, /Import/)
})
