import { beforeEach, expect, test } from 'bun:test'

import { withPhoneContext } from '@/lib/agent/devices/phone'
import { useAgentDb } from '@/lib/test/doubles/agent-db'

import { defaultDeviceToolDeps } from './device-tool'
import { createLocalPhoneHandler } from './local-phone'

import type { DeviceToolDeps } from './device-tool'
import type { AgentConversation } from '@/lib/agent/db'
import type { AgentDevice } from '@/lib/agent/devices/store'

const ctx = { userId: 'owner', teamId: 'team', sessionId: 's', turnKey: 'now', locale: 'en' }
let conversation: AgentConversation
let phone: AgentDevice

let direct: AgentConversation | null = null

useAgentDb({
  getConversationBySessionId: (id) => Promise.resolve(id === 'direct' ? direct : conversation),
})

beforeEach(() => {
  conversation = {
    ...ctx,
    title: 'Private task',
    firstMessage: 'Read the test form',
    messageCount: 1,
    createdAt: new Date(),
    lastActiveAt: new Date(),
    generalAccess: 'none',
    phoneDeviceId: 'android',
    claudeCodePreviewContext: {
      activeTurnKey: 'now',
      activeTurnOrigin: 'user',
      activeHumanUserId: 'owner',
    },
  }
  phone = {
    userId: 'owner',
    deviceId: 'android',
    kind: 'phone',
    credentialHash: 'hash',
    allowLocalExec: false,
  } as AgentDevice
})

function fixture(response: unknown = { nodes: [] }, enabled = true) {
  const calls: unknown[] = []
  const audit: string[] = []
  const frames: unknown[] = []
  const connect: DeviceToolDeps['connect'] = (_, device, owner, purpose) => {
    const listeners = new Map<string, (event: { data?: unknown }) => void>()

    return {
      addEventListener: (type, listener) => {
        listeners.set(type, listener)
      },
      connect: () => {
        listeners.get('open')?.({})

        return Promise.resolve()
      },
      close: () => {
        listeners.clear()
      },
      send: (data) => {
        calls.push({ device, owner, purpose, frame: JSON.parse(data) as unknown })
        if (response === null) listeners.get('close')?.({})
        else listeners.get('message')?.({ data: JSON.stringify(response) })
      },
    }
  }
  const handler = createLocalPhoneHandler(
    ctx,
    {
      ...defaultDeviceToolDeps,
      connect,
      isMember: () => Promise.resolve(true),
      publish: (_, frame) => {
        frames.push(frame)

        return Promise.resolve()
      },
      audit: (entry) => {
        audit.push(entry.command)

        return Promise.resolve()
      },
    },
    () => Promise.resolve(phone),
    (rule) =>
      Promise.resolve(
        enabled &&
          rule.ruleId === 'rule' &&
          rule.revision === 2 &&
          rule.userId === 'owner' &&
          rule.deviceId === 'android' &&
          rule.sessionId === 's' &&
          rule.teamId === 'team',
      ),
  )

  return { handler, calls, audit, frames }
}

test('phone input uses the selected phone without computer access and audits only the operation', async () => {
  const { handler, calls, audit } = fixture()
  const input = { tool: 'input', arguments: { id: 'e1', text: 'private input' } }

  expect((await handler(input)).structuredContent).toEqual({ nodes: [] })
  expect(calls).toEqual([
    {
      device: 'android',
      owner: 'owner',
      purpose: 'phone',
      frame: {
        callId: expect.stringMatching(/^nuphos-/u),
        t: 'call',
        session: 's',
        turn: 'now',
        ...input,
      },
    },
  ])
  expect(audit).toEqual(['[phone] input', '[phone] input'])
})

test('each action checks selection, owner, device grant, turn and conversation privacy', async () => {
  const { handler, calls } = fixture()
  const read = { tool: 'screen_read' }

  expect((await handler({ ...read, device: 'other' })).isError).toBe(true)
  expect((await handler({ tool: 'exec' })).isError).toBe(true)
  const original = conversation

  for (const change of [
    { generalAccess: 'view' as const },
    { participantIds: ['guest'] },
    { phoneDeviceId: undefined },
    {
      claudeCodePreviewContext: {
        ...original.claudeCodePreviewContext,
        activeHumanUserId: 'other',
      },
    },
    {
      claudeCodePreviewContext: {
        ...original.claudeCodePreviewContext,
        activeTurnKey: 'different',
      },
    },
    {
      claudeCodePreviewContext: {
        ...original.claudeCodePreviewContext,
        activeTurnOrigin: 'trigger' as const,
      },
    },
  ]) {
    conversation = { ...original, ...change }
    expect((await handler(read)).isError).toBe(true)
  }
  conversation = original
  const paired = phone

  for (const change of [
    { userId: 'other' },
    { credentialHash: undefined },
    { kind: undefined },
    { allowLocalExec: true },
  ]) {
    phone = { ...paired, ...change }
    expect((await handler(read)).isError).toBe(true)
  }
  expect(calls).toHaveLength(0)
})

test('an interrupted phone call reports an unknown result without replay', async () => {
  const { handler, calls } = fixture(null)
  const result = await handler({ tool: 'click', arguments: { id: 'e1' } })

  expect(result.isError).toBe(true)
  expect(JSON.stringify(result.content)).toContain('result_unknown')
  expect(calls).toHaveLength(1)
})

test('a stale target preserves the fresh screen for the next decision', async () => {
  const result = await fixture({ error: 'stale_target', nodes: [{ id: 'e2' }] }).handler({
    tool: 'click',
    arguments: { id: 'e1' },
  })

  expect(result.isError).toBe(true)
  expect(JSON.stringify(result.content)).toContain('e2')
})

test('only an explicit screenshot carries JPEG bytes to MCP and never into the saved frame', async () => {
  const image = { imageBase64: '/9j/2Q==', width: 720, height: 1280, mimeType: 'image/jpeg' }
  const { handler, frames } = fixture(image)
  const screenshot = await handler({ tool: 'screenshot', arguments: { package: 'example.app' } })

  expect(screenshot.content).toEqual([
    { type: 'text', text: expect.stringContaining('ask the user') },
    { type: 'image', mimeType: image.mimeType, data: image.imageBase64 },
  ])
  expect(screenshot.structuredContent).toBeUndefined()
  expect(JSON.stringify(frames)).not.toContain(image.imageBase64)
  const ordinary = await handler({ tool: 'screen_read' })

  expect(ordinary.isError).toBe(true)
  expect(JSON.stringify(ordinary)).not.toContain(image.imageBase64)
})

test('the phone rejects missing targets before dispatch and cannot read arbitrary paths', async () => {
  const { handler, calls } = fixture()

  for (const args of [
    { tool: 'file_read', arguments: { path: '/private' } },
    { tool: 'file_list', arguments: { path: 'a/../b' } },
    { tool: 'file_list', arguments: { offset: -1 } },
    { tool: 'file_read', arguments: { path: 'content://provider/id' } },
    { tool: 'file_write', arguments: { path: 'a\\b', text: 'x' } },
    { tool: 'file_write', arguments: { path: 'a', name: 'b', text: 'x' } },
    { tool: 'file_write', arguments: { text: 'x' } },
    { tool: 'notification_read' },
    { tool: 'notification_reply', arguments: { package: 'a', text: 'ok' } },
    { tool: 'screenshot', arguments: { package: '' } },
  ]) {
    expect((await handler(args)).isError).toBe(true)
  }
  expect(calls).toHaveLength(0)
})

test('read tools preserve the selected content and use the existing phone tunnel', async () => {
  const payload = { text: '设备 A01，温度 26.5℃' }
  const { handler, calls } = fixture(payload)

  for (const args of [
    { tool: 'file_read' },
    { tool: 'notification_read', arguments: { package: 'app' } },
    { tool: 'battery' },
  ]) {
    expect((await handler(args)).structuredContent).toEqual(payload)
  }
  expect(calls).toHaveLength(3)
})

test('declined writes are surfaced once and do not leak content to the operation audit', async () => {
  for (const args of [
    { tool: 'file_write', arguments: { name: 'test.txt', text: 'hello' } },
    { tool: 'notification_reply', arguments: { package: 'app', key: 'key01', text: 'hello' } },
  ]) {
    const { handler, calls, audit } = fixture({ error: 'cancelled' })
    const result = await handler(args)

    expect(result.isError).toBe(true)
    expect(JSON.stringify(result.content)).toContain('cancelled')
    expect(calls).toHaveLength(1)
    expect(audit).toEqual([`[phone] ${args.tool}`, `[phone] ${args.tool}`])
  }
})

test('only the current enabled rule can use an automation stream on its dedicated Task', async () => {
  const { handler, calls } = fixture()
  const read = { tool: 'file_read', unattended: false }
  const turn = {
    activeTurnKey: 'now',
    activeTurnOrigin: 'trigger' as const,
    activePhoneRule: { ruleId: 'rule', revision: 2 },
  }

  conversation.claudeCodePreviewContext = turn
  expect((await handler(read)).isError).toBe(true)
  conversation.phoneRuleId = 'rule'
  expect((await fixture({}, false).handler(read)).isError).toBe(true)
  expect((await handler(read)).isError).toBeFalsy()
  expect(calls).toMatchObject([{ purpose: 'phoneAutomation', frame: { tool: 'file_read' } }])
  expect(
    (await handler({ ...read, tool: 'share_to_app', arguments: { text: 'test' } })).isError,
  ).toBe(true)
  turn.activePhoneRule.revision = 1
  expect((await handler(read)).isError).toBe(true)
  expect(calls).toHaveLength(1)
})

test('only the selected phone in the owner’s private turn gets routing guidance', () => {
  const note = withPhoneContext('page', conversation, 'owner')

  expect(note).toStartWith('page\n\n')
  expect(note).toContain('nuphos-tools.local_phone')
  expect(withPhoneContext('page', conversation, 'other')).toBe('page')
  expect(withPhoneContext('page', { ...conversation, participantIds: ['other'] }, 'owner')).toBe(
    'page',
  )
  expect(
    withPhoneContext(undefined, { ...conversation, phoneDeviceId: undefined }, 'owner'),
  ).toBeUndefined()
})

test('a bound Bot uses the normal phone tunnel only while its owner chat stays private', async () => {
  const { handler, calls } = fixture()

  conversation.avatar = '07-ada'
  conversation.claudeCodePreviewContext = {
    activeTurnKey: 'now',
    activeTurnOrigin: 'trigger',
    ownerPhoneChatId: 'direct',
  }
  direct = { ...conversation, sessionId: 'direct', kind: 'channel', agentSessionIds: ['s'] }
  const read = () => handler({ tool: 'screen_read' })

  expect((await read()).isError).not.toBe(true)
  expect(calls).toMatchObject([{ purpose: 'phone' }])
  direct.participantIds = ['another']
  expect((await read()).isError).toBe(true)
  direct.participantIds = []
  conversation.public = true
  expect((await read()).isError).toBe(true)
  expect(calls).toHaveLength(1)
})

test('private chats and private owner Bot chats fall back to the sole online phone when unset', async () => {
  conversation.phoneDeviceId = undefined
  conversation.claudeCodePreviewContext!.activePhoneId = 'android'
  const { handler, calls } = fixture()

  expect((await handler({ tool: 'screen_read' })).isError).not.toBe(true)

  conversation.avatar = '07-ada'
  conversation.claudeCodePreviewContext = {
    activeTurnKey: 'now',
    activeTurnOrigin: 'trigger',
    ownerPhoneChatId: 'direct',
    activePhoneId: 'android',
  }
  direct = { ...conversation, sessionId: 'direct', kind: 'channel', agentSessionIds: ['s'] }
  expect((await handler({ tool: 'screen_read' })).isError).not.toBe(true)
  expect(calls).toHaveLength(2)
  conversation.phoneDisabled = true
  expect((await handler({ tool: 'screen_read' })).isError).toBe(true)
  expect(calls).toHaveLength(2)
})

test('folder tools forward relative paths without recording them in audit', async () => {
  const { handler, calls, audit } = fixture({ entries: [] })
  const path = '笔记/a.txt'
  const commands = [
    { tool: 'file_list', arguments: {} },
    { tool: 'file_list', arguments: { path: '笔记', offset: 50 } },
    { tool: 'file_read', arguments: { path } },
    { tool: 'file_write', arguments: { path, text: 'new' } },
  ]

  for (const command of commands) expect((await handler(command)).isError).not.toBe(true)
  expect(calls).toMatchObject(commands.map((frame) => ({ frame })))
  expect(JSON.stringify(audit)).not.toContain(path)
})
