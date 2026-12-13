// The desktop shim and the login process both launch the same pinned DSH entry.
// Android can execute the packaged Node ELF, but not an unpacked npm script.
import { dirname, join } from 'node:path'

export function cmdShell(file, args = []) {
  const modules = join(process.env.DSH_ENGINE, 'node_modules')
  return {
    file,
    args: [
      '--expose-internals',
      '--require',
      join(modules, '@dsh-android/bundle-android/android-env.cjs'),
      join(modules, '@deepseek-ai/dsh/lib/bin.js'),
      ...args,
    ],
    shell: false,
  }
}

export function loginEnv() {
  const env = { DSH_NATIVE_DIR: dirname(process.env.NUPHOS_AGENT_EXECUTABLE) }
  for (const name of [
    'LD_LIBRARY_PATH',
    'SSL_CERT_FILE',
    'NODE_EXTRA_CA_CERTS',
    'TMPDIR',
    'DSH_BASH_SHELL',
    'DSH_RG_PATH',
    'DSH_ANDROID_TZ',
  ])
    if (process.env[name]) env[name] = process.env[name]
  return env
}
