import assert from 'node:assert/strict'
import test from 'node:test'
import { mergeTasks, workspaceState } from '../src/kernel/workspaceState.js'

test('recent SSE updates survive stale history and terminal states do not regress', () => {
  const live = { taskId: 'a', status: 'RUNNING', progress: 75, timestamp: '2026-01-02T00:00:00Z' }
  const other = { taskId: 'b', status: 'SUCCEEDED', progress: 100, updatedAt: '2026-01-01T00:00:00Z' }
  const current = mergeTasks([live], [other, { ...live, progress: 20 }], 20)
  assert.deepEqual(current, [live, other])
  const done = { ...live, status: 'SUCCEEDED', progress: 100 }
  assert.deepEqual(mergeTasks(current, [done, live], 1), [done])
})

test('session identifiers stay scoped to the active teacher and project', () => {
  const values = new Map()
  globalThis.sessionStorage = {
    getItem: key => values.get(key),
    setItem: (key, value) => values.set(key, value),
  }
  try {
    workspaceState('t', 'p').write({ sessionId: 's' })
    assert.equal(workspaceState('t', 'p').read().sessionId, 's')
    assert.deepEqual(workspaceState('t2', 'p').read(), {})
    assert.deepEqual(workspaceState('t', 'p2').read(), {})
  } finally {
    delete globalThis.sessionStorage
  }
})
