import assert from 'node:assert/strict'
import { mkdirSync, readFileSync, writeFileSync, mkdtempSync, realpathSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { test } from 'node:test'

import { cmdShell, loginEnv } from '../dsh-command.mjs'
import { linkProvider, prepareProfile, zenmuxCatalog, zenmuxPatch } from '../dsh-profile.mjs'
import { runtimeStatus } from '../phone-lib.ts'

test('phone lists both runtimes with independent sign-in state', () => {
  for (const loggedIn of [true, false]) {
    const result = runtimeStatus(
      { authenticated: !loggedIn, apiKey: false, version: 'codex' },
      { loggedIn, version: '0.2.2-rc.5' },
    )
    assert.deepEqual(result.agentInventory, ['codex', 'dsh'])
    assert.deepEqual(result.agents.dsh, {
      cli: { installed: true, loggedIn },
      version: '0.2.2-rc.5',
    })
    assert.deepEqual(result.agents.codex, {
      cli: { installed: true, loggedIn: !loggedIn, apiKey: false },
      version: 'codex',
    })
  }
})

test('DSH runs with its own native launcher and no gateway credentials in login env', () => {
  process.env.DSH_ENGINE = '/app/engine'
  process.env.NUPHOS_AGENT_EXECUTABLE = '/native/libdshnode.so'
  process.env.OPENAB_ACP_AUTH_KEY = 'fixture'
  const launch = cmdShell(process.env.NUPHOS_AGENT_EXECUTABLE, ['--profile', 'acp'])
  assert.equal(launch.shell, false)
  assert.deepEqual(launch.args.slice(-3), [
    '/app/engine/node_modules/@deepseek-ai/dsh/lib/bin.js',
    '--profile',
    'acp',
  ])
  assert.equal(loginEnv().DSH_NATIVE_DIR, '/native')
  assert.ok(!('OPENAB_ACP_AUTH_KEY' in loginEnv()))
})

test('ZenMux profile stores the key reference, preserves model ordering and rejects malformed IDs', () => {
  const profile = zenmuxPatch('deepseek/flash, deepseek/pro,deepseek/flash')
  const provider = profile.find((row) => row.insert).insert[0].config.providers.zenmux
  assert.equal(provider.apiKeyEnv, 'ZENMUX_API_KEY')
  assert.equal(provider.baseURL, 'https://zenmux.dev/api/v1')
  assert.deepEqual(
    provider.models.map(({ id }) => id),
    ['deepseek/flash', 'deepseek/pro'],
  )
  assert.equal(profile.at(-1).config.model, 'deepseek/flash')
  for (const value of ['', 'a,', 'a\nmodel: other', 'a b']) assert.throws(() => zenmuxPatch(value))
})

test('a profile outside the APK finds its provider again after a bundle update', (t) => {
  const root = mkdtempSync(join(tmpdir(), 'dsh-test-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const profile = join(root, 'user', 'profiles', 'acp')
  const plugin = 'node_modules/@snnh/dsh-llm-service-lite'
  for (const stamp of ['first', 'second']) {
    const engine = join(root, stamp)
    mkdirSync(join(engine, plugin), { recursive: true })
    linkProvider(profile, engine)
    assert.equal(realpathSync(join(profile, plugin)), realpathSync(join(engine, plugin)))
    rmSync(engine, { recursive: true })
  }
})

test('migrate existing ZenMux profiles once without changing models or custom routes', (t) => {
  const root = mkdtempSync(join(tmpdir(), 'dsh-profile-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const file = join(root, 'cordis.patch.yml')
  const current = JSON.stringify(zenmuxPatch('deepseek/flash,deepseek/pro'))
  writeFileSync(file, current.replace('zenmux.dev', 'zenmux.ai'))
  prepareProfile(file)
  prepareProfile(file)
  assert.equal(readFileSync(file, 'utf8'), current)
  for (const value of [current.replace('zenmux.dev', 'custom.invalid'), '- id: acp\n']) {
    writeFileSync(file, value)
    prepareProfile(file)
    assert.equal(readFileSync(file, 'utf8'), value)
  }
})

test('new task gets the configured ACP choices, including a single custom route, only while signed in', (t) => {
  const root = mkdtempSync(join(tmpdir(), 'dsh-catalog-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const file = join(root, 'cordis.patch.yml')
  const codex = { authenticated: false, apiKey: false, version: 'codex' }
  for (const ids of [['vendor/model:route'], ['vendor/pro', 'vendor/model:route']]) {
    writeFileSync(file, JSON.stringify(zenmuxPatch(ids.join(','))))
    const models = zenmuxCatalog(file)
    const choices = ids.map((name) => ({ name, id: JSON.stringify(['zenmux', name]) }))
    const dsh = { version: 'dsh', loggedIn: true, models }
    assert.deepEqual(runtimeStatus(codex, dsh).agents.dsh, {
      cli: { installed: true, loggedIn: true },
      version: 'dsh',
      models: {
        models: choices,
        defaultModel: choices[0].id,
        controls: Object.fromEntries(choices.map(({ id }) => [id, { effort: [], fast: [] }])),
      },
    })
    assert.deepEqual(runtimeStatus(codex, { ...dsh, loggedIn: false }).agents.dsh, {
      cli: { installed: true, loggedIn: false },
      version: 'dsh',
    })
  }
  writeFileSync(file, 'custom: yaml')
  assert.equal(zenmuxCatalog(file), undefined)
})

test('Flash image inputs survive profile migration without changing unrelated model modalities', (t) => {
  const root = mkdtempSync(join(tmpdir(), 'dsh-vision-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const file = join(root, 'cordis.patch.yml')
  const profile = zenmuxPatch('deepseek/deepseek-v4.1-flash:deepseek,other/text')
  const models = profile.find((row) => row.insert).insert[0].config.providers.zenmux.models
  assert.deepEqual(
    models.map((m) => m.capabilities.modalities),
    [['text', 'image'], ['text']],
  )
  const expected = JSON.stringify(profile)
  models[0].capabilities.modalities = ['text']
  writeFileSync(file, JSON.stringify(profile))
  prepareProfile(file)
  prepareProfile(file)
  assert.equal(readFileSync(file, 'utf8'), expected)
})
