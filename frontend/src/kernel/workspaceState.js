// Keep tabs independent. Persist identifiers only, never message or material content.
export function workspaceState(teacherId, projectId = '') {
  const key = JSON.stringify(['teacher-ai', teacherId, projectId])
  return {
    read() {
      try {
        return JSON.parse(sessionStorage.getItem(key)) || {}
      } catch {
        return {}
      }
    },
    write(value) {
      try {
        sessionStorage.setItem(key, JSON.stringify(value))
      } catch {
        // Storage can be disabled. The current tab still works in memory.
      }
    },
  }
}

export function mergeTasks(current, incoming, limit) {
  const tasks = new Map(current.map(task => [task.taskId, task]))
  for (const task of incoming) {
    const old = tasks.get(task.taskId)
    if (old && ['SUCCEEDED', 'FAILED'].includes(old.status)) continue
    if (old && task.progress < old.progress && !['SUCCEEDED', 'FAILED'].includes(task.status)) continue
    tasks.set(task.taskId, task)
  }
  const time = task => Date.parse(task.updatedAt || task.timestamp || task.createdAt) || 0
  return [...tasks.values()].sort((a, b) => time(b) - time(a)).slice(0, limit)
}
