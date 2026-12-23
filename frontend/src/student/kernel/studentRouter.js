import { onScopeDispose, shallowRef } from 'vue'

export function routeParams(hash = '', search = '') {
  const params = new URLSearchParams(search)
  const query = hash.indexOf('?')
  if (query >= 0) {
    for (const [key, value] of new URLSearchParams(hash.slice(query + 1))) params.set(key, value)
  }
  return params
}

export function parseRoute(hash = '', search = '') {
  const params = routeParams(hash, search)
  const path = hash.split('?')[0].replace(/^#/, '').replace(/\/$/, '')
  const match = /^\/(student\/course|embed\/fanya)\/([^/]+)$/.exec(path)
  const teacher = { name: 'teacher' }
  let publicationId = params.get('publicationId')
  if (match) {
    try {
      publicationId = decodeURIComponent(match[2])
    } catch {
      return teacher
    }
    if (match[1] === 'student/course') return { name: 'student-classroom', publicationId, embedded: false }
  } else if (path === '/student' || (!path && params.get('mode') === 'student' && !params.get('embed'))) {
    return { name: 'student-catalog' }
  } else if (path || params.get('embed') !== 'fanya' || !publicationId) {
    return teacher
  }
  return {
    name: 'fanya-embed', publicationId, embedded: true,
    fanyaUserId: params.get('fanyaUserId'), fanyaCourseId: params.get('fanyaCourseId'),
  }
}

export function useAppRoute() {
  const read = () => parseRoute(window.location.hash, window.location.search)
  const route = shallowRef(read())
  const update = () => { route.value = read() }
  for (const event of ['hashchange', 'popstate']) {
    window.addEventListener(event, update)
    onScopeDispose(() => window.removeEventListener(event, update))
  }
  return route
}

export function navigateToTeacher() {
  window.location.hash = '/teacher'
}

export function navigateToStudentCatalog() {
  window.location.hash = '/student'
}

export function navigateToCourse(publicationId, opts = {}) {
  const params = new URLSearchParams()
  for (const key of ['fanyaUserId', 'fanyaCourseId']) {
    if (opts[key]) params.set(key, opts[key])
  }
  const path = opts.embedded ? '/embed/fanya/' : '/student/course/'
  window.location.hash = path + encodeURIComponent(publicationId) + (params.size ? '?' + params : '')
}

export function buildFanyaEmbedUrl(publicationId) {
  const hash = '#/embed/fanya/' + encodeURIComponent(publicationId)
  if (typeof window === 'undefined' || !window.location?.origin) return '/' + hash
  const url = new URL(window.location.pathname, window.location.origin)
  url.hash = '/embed/fanya/' + encodeURIComponent(publicationId)
  return url.href
}
