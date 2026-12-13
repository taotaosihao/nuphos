import {
  lstatSync,
  mkdirSync,
  readFileSync,
  renameSync,
  writeFileSync,
  readlinkSync,
  symlinkSync,
  unlinkSync,
} from 'node:fs'
import { dirname, join } from 'node:path'

// The Android engine prunes the desktop provider SDKs. Use its lightweight
// OpenAI-compatible provider with a credential reference, never an inline key.
export const basePatch = [
  { id: 'llm-pi-ai', disabled: true },
  { id: 'otel', disabled: true },
  { id: 'session-telemetry-otel', disabled: true },
]

export const zenmuxURL = 'https://zenmux.dev/api/v1'

const flashVision = (id) => /^(?:deepseek\/)?deepseek-v4(?:\.1)?-flash(?::|$)/i.test(id)

// Only migrate the JSON profile written by the previous Android sign-in helper.
// Leave custom YAML and all other providers alone.
export function prepareProfile(file) {
  if (!lstatSync(file, { throwIfNoEntry: false })) {
    writeFileSync(file, JSON.stringify(basePatch), { mode: 0o600 })
    return
  }
  let rows
  try {
    rows = JSON.parse(readFileSync(file, 'utf8'))
  } catch (error) {
    if (error instanceof SyntaxError) return
    throw error
  }
  if (!Array.isArray(rows)) return
  const plugin = rows
    .flatMap((row) => row?.insert ?? [])
    .find((row) => row?.id === 'llm-service-lite')
  const route = plugin?.config?.providers?.zenmux
  if (
    route?.apiKeyEnv !== 'ZENMUX_API_KEY' ||
    !['https://zenmux.ai/api/v1', zenmuxURL].includes(route.baseURL)
  )
    return
  let changed = route.baseURL !== zenmuxURL
  for (const model of Array.isArray(route.models) ? route.models : []) {
    if (!flashVision(model?.id)) continue
    const modes = model.capabilities?.modalities ?? ['text']
    if (!Array.isArray(modes) || modes.includes('image')) continue
    model.capabilities = { ...model.capabilities, modalities: [...modes, 'image'] }
    changed = true
  }
  if (!changed) return
  route.baseURL = zenmuxURL
  const next = file + '.next'
  writeFileSync(next, JSON.stringify(rows), { mode: 0o600 })
  renameSync(next, file)
}

// Give the task picker the configured IDs while the adapter starts. Its ACP
// values are provider/model pairs. Only send names and IDs from this file.
export function zenmuxCatalog(file) {
  try {
    const rows = JSON.parse(readFileSync(file, 'utf8'))
    const plugin = rows
      .flatMap((row) => row?.insert ?? [])
      .find((row) => row?.id === 'llm-service-lite')
    const route = plugin?.config?.providers?.zenmux
    if (route?.apiKeyEnv !== 'ZENMUX_API_KEY' || route.baseURL !== zenmuxURL) return
    const ids = route.models.map(({ id }) => id)
    if (!ids.length || ids.length > 32 || !ids.every(validId)) return
    const models = ids.map((name) => ({ id: JSON.stringify(['zenmux', name]), name }))
    return {
      models,
      defaultModel: models[0].id,
      controls: Object.fromEntries(models.map(({ id }) => [id, { effort: [], fast: [] }])),
    }
  } catch {
    // Other profiles (including custom YAML) are discovered through ACP only.
    return undefined
  }
}

const validId = (id) => typeof id === 'string' && /^[a-zA-Z0-9][a-zA-Z0-9._:/-]{0,159}$/.test(id)

export function zenmuxPatch(raw) {
  const ids = [...new Set(raw.split(',').map((id) => id.trim()))]
  if (ids.length > 32 || !ids.every(validId)) throw new Error('Invalid model ID')
  const models = ids.map((id) => ({
    id,
    contextWindow: 65536,
    maxTokens: 8192,
    defaults: { maxTokens: 8192 },
    capabilities: { modalities: flashVision(id) ? ['text', 'image'] : ['text'] },
  }))
  const zenmux = {
    displayName: 'ZenMux',
    interfaceType: 'openai-chat-completions',
    baseURL: zenmuxURL,
    apiKeyEnv: 'ZENMUX_API_KEY',
    includeUsage: true,
    models,
  }
  return [
    ...basePatch,
    {
      insert: [
        {
          id: 'llm-service-lite',
          name: '@snnh/dsh-llm-service-lite',
          config: { providers: { zenmux } },
        },
      ],
    },
    { id: 'acp', config: { provider: 'zenmux', model: ids[0] } },
  ]
}

// Cordis resolves a user profile's plugin names relative to the profile. Android
// unpacks the engine into a new directory on each update, outside the account.
export function linkProvider(profile, engine) {
  const name = '@snnh/dsh-llm-service-lite'
  const link = join(profile, 'node_modules', name)
  const target = join(engine, 'node_modules', name)
  mkdirSync(dirname(link), { recursive: true, mode: 0o700 })
  const existing = lstatSync(link, { throwIfNoEntry: false })
  if (existing && (!existing.isSymbolicLink() || readlinkSync(link) === target)) return
  if (existing) unlinkSync(link)
  symlinkSync(target, link)
}
