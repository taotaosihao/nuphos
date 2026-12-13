// The one custom agent of this computer: a program the owner chose that speaks ACP. Nuphos runs
// it as given and signs nothing in for it. It is saved in a file only the owner can read, beside
// custom-providers.json and never in the agent's own home; nothing of it comes from the team.

import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import path from 'node:path'

import { envValue, executable, homeOf } from './agent-cli-apps.ts'

import type { LocalRuntimeControllerDeps, RuntimeProcess } from './controller-types.ts'

/** `command` is an absolute path, so what runs is never decided by a PATH lookup. */
import type { CustomAgentInput } from '../../../src/api/local-agent-providers.ts'

export type CustomAgent = CustomAgentInput

const FILE = 'custom-agent.json'
const ENV_NAME = /^[A-Za-z_]\w{0,127}$/u
const MAX_ARGS = 64

/** Normalises a form value into a CustomAgent, or throws what is wrong with it. */
export function parseCustomAgent(value: unknown): CustomAgent {
  const { command, args = [], env = {}, profile } = (value ?? {}) as Partial<CustomAgent>

  if (typeof command !== 'string' || !path.isAbsolute(command))
    throw new Error('The command must be the absolute path of a program.')
  if (!Array.isArray(args) || args.length > MAX_ARGS || args.some((arg) => typeof arg !== 'string'))
    throw new Error(`Arguments must be up to ${String(MAX_ARGS)} strings.`)
  const entries = Object.entries(env)

  if (entries.some(([name, text]) => !ENV_NAME.test(name) || typeof text !== 'string'))
    throw new Error('Environment variables need a name like MY_KEY and a text value.')

  if (profile !== undefined && profile !== 'existing' && profile !== 'isolated')
    throw new Error('Pick an existing or isolated Agent profile.')

  return { command, args, env, ...(profile ? { profile } : {}) }
}

export function readCustomAgent(dir: string): CustomAgent | null {
  try {
    return parseCustomAgent(JSON.parse(readFileSync(path.join(dir, FILE), 'utf8')))
  } catch {
    return null
  }
}

/** Saves the agent, or with null removes it. The file holds the owner's env, so it is 0600. */
export function saveCustomAgent(dir: string, value: unknown): void {
  if (value === null) return rmSync(path.join(dir, FILE), { force: true })
  const agent = parseCustomAgent(value)

  mkdirSync(dir, { recursive: true })
  writeFileSync(path.join(dir, FILE), JSON.stringify(agent), { mode: 0o600 })
}

/** A probe in which the saved program stands in for the CLI and the sign-in, found beside the home. */
export function withCustomAgentStatus(
  probe: LocalRuntimeControllerDeps['probeCli'],
): LocalRuntimeControllerDeps['probeCli'] {
  return async (provider, env, agentHome) => {
    if (provider !== 'custom') return probe(provider, env, agentHome)
    const agent = agentHome ? readCustomAgent(path.dirname(agentHome)) : null

    return agent && executable(agent.command)
      ? { installed: true, path: agent.command, loggedIn: true }
      : { installed: false }
  }
}

// These variables point at existing local profiles. Do not copy the owner's entire environment:
// the selected agent already reads its own credentials the same way it does outside Nuphos.
const PROFILE_DIRS = [
  'CODEX_HOME',
  'CLAUDE_CONFIG_DIR',
  'DSH_HOME',
  'HERMES_HOME',
  'PI_CODING_AGENT_DIR',
  'XDG_CONFIG_HOME',
  'XDG_DATA_HOME',
  'XDG_STATE_HOME',
]

/** The live launch and model probe must run the same command against the same profile. */
export function customAgentLaunchEnv(
  provider: string,
  agentHome: string,
  env: NodeJS.ProcessEnv,
): Record<string, string> | undefined {
  const saved = provider === 'custom' ? readCustomAgent(path.dirname(agentHome)) : null

  if (!saved) return undefined
  const { NUPHOS_EXISTING_AGENT_HOME: _reserved, ...explicit } = saved.env
  const inherited =
    saved.profile === 'existing'
      ? Object.fromEntries(
          PROFILE_DIRS.flatMap((name) => {
            const value = envValue(env, name)

            return value ? [[name, value]] : []
          }),
        )
      : {}

  return {
    ...inherited,
    ...explicit,
    ...(saved.profile === 'existing' ? { NUPHOS_EXISTING_AGENT_HOME: homeOf(env) } : {}),
    NUPHOS_AGENT_ARGS: JSON.stringify(saved.args),
  }
}

/** An openab process that hands the saved program's arguments and env to the shim. */
export function withCustomAgentLaunch(process: RuntimeProcess): RuntimeProcess {
  return {
    ...process,
    start: (options) => {
      const env = customAgentLaunchEnv(options.provider, options.agentHome, options.env ?? {})

      return process.start(
        env ? { ...options, secretEnv: { ...options.secretEnv, ...env } } : options,
      )
    },
  }
}
