import { spawn, spawnSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { once } from 'node:events'
import { readdir } from 'node:fs/promises'
import { createServer as createSocket } from 'node:net'
import { isAbsolute, join } from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import { fileURLToPath } from 'node:url'
import { createServer as createViteServer } from 'vite'

const host = '127.0.0.1'
const frontendDirectory = fileURLToPath(new URL('./', import.meta.url))
const backendDirectory = fileURLToPath(new URL('../backend/', import.meta.url))
const checkout = createHash('sha256').update(frontendDirectory).digest('hex')
const apiPath = '/api/system/info'
const origin = port => `http://${host}:${port}`

function configuredPort(name, defaultPort) {
  const value = process.env[name] ?? String(defaultPort)
  const port = Number(value)
  if (!/^\d+$/.test(value) || port < 1 || port > 65535) {
    throw new Error(`${name} 需要是 1–65535 之间的端口号`)
  }
  return port
}

async function fetchLocal(url, format) {
  try {
    const response = await fetch(url, { signal: AbortSignal.timeout(1500), redirect: 'error' })
    if (response.ok) return await response[format]()
  } catch {
    // A service may close the connection or return a non-JSON response.
  }
}

async function systemInfo(port) {
  const api = await fetchLocal(`${origin(port)}${apiPath}`, 'json')
  if (api?.code === 0 && typeof api.data?.chatModel === 'string' && api.data.mockFlags) {
    return api.data
  }
}

async function matchesFrontend(port, backend) {
  const url = origin(port)
  const [html, marker, api] = await Promise.all([
    fetchLocal(url, 'text'),
    fetchLocal(`${url}/__teacher-ai-demo`, 'json'),
    systemInfo(port),
  ])
  if (!html?.includes('<title>Teacher-AI 互动备课工作台</title>') || !api) return false
  return marker?.checkout === checkout && marker?.target === origin(backend.port)
}

async function isFree(port) {
  const socket = createSocket().listen(port, host)
  try {
    await once(socket, 'listening')
  } catch (error) {
    if (error.code === 'EADDRINUSE' || error.code === 'EACCES') return false
    throw error
  }
  await new Promise(resolve => socket.close(resolve))
  return true
}

async function selectPort(label, preferred, identify, excludedPort) {
  for (let offset = 0; offset < 20; offset++) {
    const port = ((preferred - 1 + offset) % 65535) + 1
    if (port === excludedPort) continue
    if (await isFree(port)) return { port }
    const info = await identify(port)
    if (info) return { port, info }
    console.log(`${label}端口 ${port} 无法使用，检查下一端口。`)
  }
  throw new Error(`无法为${label}找到可用端口，起始端口为 ${preferred}`)
}

const windows = process.platform === 'win32'
const mavenCommand = windows ? 'cmd.exe' : 'mvn'
const mavenArgs = args => windows ? ['/d', '/c', 'mvn.cmd', ...args] : args

function javaExecutable() {
  let javaHome = process.env.JAVA_HOME
  if (!javaHome) {
    const version = spawnSync(mavenCommand, mavenArgs(['-v']), { encoding: 'utf8', windowsHide: true })
    javaHome = version.stdout?.match(/^Java version: [^\r\n]*, runtime: ([^\r\n]+)/m)?.[1].trim()
  }
  if (!javaHome || !isAbsolute(javaHome)) {
    throw new Error('请将 JAVA_HOME 指向 JDK 的绝对路径')
  }
  return join(javaHome, 'bin', windows ? 'java.exe' : 'java')
}

function buildDemo() {
  const args = ['-B', '-pl', 'app-bootstrap', '-am', '-DskipTests',
    '-Dteacherai.buildDirectory=target/demo', 'package']
  return spawn(mavenCommand, mavenArgs(args), {
    cwd: backendDirectory,
    stdio: 'inherit',
    windowsHide: true,
  })
}

async function waitForBackend(port, processExit) {
  const deadline = Date.now() + 120_000
  while (Date.now() < deadline) {
    const info = await Promise.race([systemInfo(port), processExit])
    if (info) return info
    await Promise.race([delay(500), processExit])
  }
  throw new Error(`后端启动超时（${origin(port)}）`)
}

async function main() {
  const frontendPort = configuredPort('TEACHER_AI_FRONTEND_PORT', 15174)
  const backendPort = configuredPort('TEACHER_AI_BACKEND_PORT', 18082)
  const backend = await selectPort('后端', backendPort, systemInfo)
  let child
  let server
  let stop
  const stopped = new Promise(resolve => { stop = resolve })
  process.once('SIGINT', stop)
  process.once('SIGTERM', stop)
  try {
    if (!backend.info) {
      const java = javaExecutable()
      const build = buildDemo()
      child = build
      const [code] = await once(build, 'exit')
      child = undefined
      if (code !== 0) throw new Error(`Maven 构建失败（退出码 ${code}）`)

      const artifacts = new URL('../backend/app-bootstrap/target/demo/', import.meta.url)
      const jars = (await readdir(artifacts)).filter(name => /^app-bootstrap-.+\.jar$/.test(name))
      if (jars.length !== 1) throw new Error('演示构建目录应包含一个 app-bootstrap JAR')
      child = spawn(java, ['-jar', fileURLToPath(new URL(jars[0], artifacts)),
        `--server.port=${backend.port}`, `--server.address=${host}`,
        `--teacherai.mock.block2-rag=${process.env.TEACHERAI_MOCK_BLOCK2_RAG === 'true'}`,
        '--app.infra.storage-root=./app-bootstrap/target/demo/storage'], {
        cwd: backendDirectory,
        stdio: 'inherit',
        windowsHide: true,
      })
      const processExit = once(child, 'exit').then(([code]) => {
        throw new Error(`后端已退出（退出码 ${code}）`)
      })
      backend.info = await waitForBackend(backend.port, processExit)
      processExit.catch(error => {
        if (child) {
          console.error(error.message)
          process.exitCode = 1
          stop()
        }
      })
    }

    const frontend = await selectPort('前端', frontendPort, port => matchesFrontend(port, backend), backend.port)
    if (!frontend.info) {
      process.env.TEACHER_AI_BACKEND_PORT = String(backend.port)
      server = await createViteServer({
        root: frontendDirectory,
        server: { host, port: frontend.port, strictPort: true },
      })
      await server.listen()
      if (!await matchesFrontend(frontend.port, backend)) throw new Error('演示前端或 API 验证失败')
    }

    console.log(`${frontend.info ? '演示已在运行' : '演示已启动'}：${origin(frontend.port)}/`)
    console.log(`后端 API：${origin(backend.port)}${apiPath}`)
    if (server || child) await stopped
  } finally {
    process.removeListener('SIGINT', stop)
    process.removeListener('SIGTERM', stop)
    await server?.close()
    if (child?.pid) {
      const ownedChild = child
      child = undefined
      ownedChild.kill()
    }
  }
}

main().catch(error => {
  console.error(`[teacher-AI demo] ${error.message}`)
  process.exitCode = 1
})
