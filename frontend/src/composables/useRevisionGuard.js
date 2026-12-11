import { onScopeDispose } from 'vue'

export function useRevisionGuard() {
  let revision = 0
  const invalidate = () => ++revision
  onScopeDispose(invalidate)
  return {
    next: invalidate,
    invalidate,
    current: () => revision,
    isCurrent: (token) => token === revision,
  }
}
