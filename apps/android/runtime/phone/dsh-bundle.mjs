// Add the DSH-Android engine to an existing, verified phone runtime bundle.
import { execFileSync } from 'node:child_process'
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { SHIM_SOURCES } from '../../../desktop/local-runtime/prepare.mjs'
import {
  patchDesktopBridge,
  patchDesktopShim,
} from '../../../desktop/local-runtime/adapter-patches.mjs'
import { patchBridgeEnv, patchBridgeEntry } from './bundle-patches.mjs'

const here = import.meta.dirname
const image = resolve(here, '../../../runtime/image')
const [base, engine, out] = process.argv.slice(2).map((file) => resolve(file))
if (!out || base === out || engine === out)
  throw Error('Usage: node dsh-bundle.mjs base.zip engine.zip out.zip')

function replace(source, before, after) {
  if (source.split(before).length !== 2) throw Error('DSH adapter anchor moved: ' + before)
  return source.replace(before, () => after)
}

function login(source) {
  let code = replace(
    source,
    "import { cmdShell } from './cmd-shell.mjs'",
    `import { cmdShell, loginEnv } from './dsh-command.mjs'
import { basePatch, zenmuxPatch } from './dsh-profile.mjs'`,
  )
  code = replace(code, '      DSH_HOME,', '      DSH_HOME,\n      ...loginEnv(),')
  code = replace(
    code,
    'const dir = await mkdtemp(join(tmpdir(),',
    'const dir = await mkdtemp(join(process.env.TMPDIR || tmpdir(),',
  )
  code = replace(
    code,
    "{ value: 'opencode-go', label: 'OpenCode Go API key' }",
    "{ value: 'zenmux', label: 'ZenMux API key' }",
  )
  code = replace(
    code,
    "'opencode-go': { message: 'OpenCode Go API key' }",
    "zenmux: { message: 'ZenMux API key' }",
  )
  code = replace(
    code,
    'const dsh = await start({ method })',
    `if (method === 'zenmux') {
    emit({ type: 'input', message: 'ZenMux model IDs (comma-separated)', placeholder: 'deepseek/deepseek-v4-flash', secret: false })
    PROFILE_PATCHES.zenmux = JSON.stringify(zenmuxPatch(await answer()))
  }
  const dsh = await start({ method })`,
  )
  return replace(
    code,
    'writeFile(file, PROFILE_PATCHES[method],',
    `writeFile(file, method === 'zenmux' ? PROFILE_PATCHES.zenmux :
    JSON.stringify(method === 'account' ? [...basePatch, { id: 'acp', config: { provider: 'deepseek-account', model: 'deepseek-v4-pro' } }] : basePatch),`,
  )
}

const stage = mkdtempSync(join(tmpdir(), 'nuphos-dsh-'))
try {
  const rt = join(stage, 'rt')
  const adapter = join(rt, 'adapters/dsh')
  mkdirSync(adapter, { recursive: true })
  const read = (file) => readFileSync(join(image, file), 'utf8')
  for (const file of SHIM_SOURCES) {
    if (file === 'cmd-shell.mjs') continue
    let code = read(file)
    if (file === 'acp-shim.mjs') code = patchDesktopShim(code)
    if (file === 'mcp-bridge-config.mjs') code = patchBridgeEnv(patchDesktopBridge(code))
    if (file === 'mcp-http-bridge.mjs') code = patchBridgeEntry(code)
    writeFileSync(join(adapter, file), code)
  }
  copyFileSync(join(here, 'dsh-command.mjs'), join(adapter, 'cmd-shell.mjs'))
  for (const file of ['dsh-command.mjs', 'dsh-profile.mjs'])
    copyFileSync(join(here, file), join(rt, file))
  writeFileSync(
    join(adapter, 'index.mjs'),
    "import { runShim } from './acp-shim.mjs'\nrunShim({provider:'dsh'})\n",
  )
  writeFileSync(join(rt, 'dsh-login.mjs'), login(read('dsh-login.mjs')))
  writeFileSync(
    join(rt, 'dsh-sign-in.mjs'),
    replace(
      read('dsh-sign-in.mjs'),
      "'opencode-go': 'OPENCODE_API_KEY'",
      "zenmux: 'ZENMUX_API_KEY'",
    ),
  )
  copyFileSync(join(image, 'opencode-login.mjs'), join(rt, 'opencode-login.mjs'))
  execFileSync('bun', ['run', 'build'], { cwd: here, stdio: 'inherit' })
  copyFileSync(join(here, 'dist/phone.cjs'), join(stage, 'phone.cjs'))
  execFileSync('python3', ['-I', join(here, 'merge-dsh.py'), base, engine, stage, out], {
    stdio: 'inherit',
  })
} finally {
  rmSync(stage, { recursive: true, force: true })
}
