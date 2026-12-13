import { beforeEach, expect, test } from 'bun:test'
import { Hono } from 'hono'

import { tunnelBus } from '@/lib/agent/devices/local-runtime/bus'
import { attachRuntimeTunnel } from '@/lib/agent/devices/local-runtime/holder'
import { runtimePresenceStore } from '@/lib/agent/devices/local-runtime/presence'
import { errorHandler } from '@/lib/errors'
import { useAgentDb } from '@/lib/test/doubles/agent-db'
import { useAgentDeviceStore } from '@/lib/test/doubles/agent-devices-store'
import { useAuthMiddleware } from '@/lib/test/doubles/auth-middleware'
import { useIdentity } from '@/lib/test/doubles/identity'

import type { AgentConversation } from '@/lib/agent/db'
import type { AgentDevice } from '@/lib/agent/devices/store'

const teamId = 'aaaaaaaaaaaaaaaaaaaaaaaa'
const userId = 'bbbbbbbbbbbbbbbbbbbbbbbb'
let session: AgentConversation
let updates: unknown[]
let extra: AgentDevice[]
const device = {
  userId,
  deviceId: 'p',
  kind: 'phone',
  credentialHash: 'hash',
  label: 'My Android',
  allowLocalExec: false,
} as AgentDevice

useAuthMiddleware({
  requireAuth: async (c, next) => {
    c.set('userId', userId)
    await next()
  },
})
useIdentity({ getTeamMembership: () => Promise.resolve({ role: 'MEMBER' }) })
useAgentDeviceStore({
  getAgentDevice: () => Promise.resolve(device),
  listAgentDevicesForUser: () =>
    Promise.resolve([
      device,
      ...extra,
      { ...device, userId: 'stranger' },
      { ...device, kind: undefined, allowLocalExec: true },
    ]),
})
useAgentDb({
  getConversationBySessionId: () => Promise.resolve(session),
  agentConversations: () => ({
    updateOne: (filter: unknown, update: unknown) => {
      updates.push({ filter, update })

      return Promise.resolve({ matchedCount: 1 })
    },
  }),
})

await import('./routes-conversation-phone')
const { agent } = await import('./router')
const app = new Hono().route('/agent', agent).onError(errorHandler)
const path = `/agent/conversations/s/phone?teamId=${teamId}`
const change = (deviceId: string | null) =>
  app.request(path, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ deviceId }),
  })

beforeEach(() => {
  session = { userId, teamId, sessionId: 's', generalAccess: 'none' } as AgentConversation
  updates = []
  extra = []
})

test('one paired phone starts off, independently of the computer grant', async () => {
  const get = await app.request(path)

  expect(await get.json()).toMatchObject({
    phone: { enabled: false, deviceId: 'p', state: 'offline' },
  })
  expect((await change('unknown')).status).toBe(409)
  expect((await change('p')).status).toBe(200)
  expect(updates).toMatchObject([
    {
      filter: {
        userId,
        teamId,
        sessionId: 's',
        'claudeCodePreviewContext.activeTurnKey': { $exists: false },
      },
      update: { $set: { phoneDeviceId: 'p' } },
    },
  ])
  session.phoneDeviceId = 'old'
  expect(await (await app.request(path)).json()).toMatchObject({ phone: { enabled: false } })
  expect((await change(null)).status).toBe(200)
  expect(updates[1]).toMatchObject({
    update: { $set: { phoneDisabled: true }, $unset: { phoneDeviceId: '' } },
  })
})

test('a participant makes phone selection unavailable', async () => {
  session.participantIds = ['guest']
  expect(await (await app.request(path)).json()).toEqual({ phones: [], phone: null })
  expect((await change('p')).status).toBe(403)
  expect(updates).toHaveLength(0)
})

test('multiple phones require a specific selection and an offline target stays selected', async () => {
  extra = [{ ...device, deviceId: 'second', label: 'Work' }]
  const list = await app.request(path)

  expect(await list.json()).toMatchObject({
    phone: null,
    phones: [
      { deviceId: 'p', enabled: false },
      { deviceId: 'second', enabled: false },
    ],
  })
  expect(await (await change('second')).json()).toMatchObject({
    phone: { deviceId: 'second', enabled: true, state: 'offline' },
  })
  session.phoneDeviceId = 'second'
  expect(await (await app.request(path)).json()).toMatchObject({
    phone: { deviceId: 'second', enabled: true },
  })
  expect(await (await change(null)).json()).toMatchObject({ phone: null })
})

test('preview opens only the selected private virtual screen and never falls back to main', async () => {
  const image = { imageBase64: '/9j/2Q==', width: 720, height: 1280, mimeType: 'image/jpeg' }
  const opened: string[] = []
  const tunnel = await attachRuntimeTunnel(
    userId,
    'p',
    {
      send: (frame) => {
        if (frame.t !== 'open') return
        opened.push(frame.purpose)
        tunnel.receive(JSON.stringify({ t: 'opened', s: frame.s }))
        tunnel.receive(JSON.stringify({ t: 'data', s: frame.s, d: JSON.stringify(image) }))
      },
      close: () => {
        throw new Error('unexpected close')
      },
    },
    {
      bus: tunnelBus(),
      presence: runtimePresenceStore(),
      kind: 'phone',
      isMember: () => Promise.resolve(true),
    },
  )
  const preview = () =>
    app.request(path.replace('/phone?', '/phone/preview?'), {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ deviceId: 'p' }),
    })

  try {
    session.phoneDeviceId = 'other'
    expect((await preview()).status).toBe(403)
    session.phoneDeviceId = 'p'
    session.participantIds = ['guest']
    expect((await preview()).status).toBe(403)
    session.participantIds = []
    tunnel.receive(
      JSON.stringify({
        t: 'status',
        status: { localPhone: true, agents: {}, virtualPreview: true },
      }),
    )
    await Bun.sleep(5)
    const response = await preview()

    expect(response.headers.get('Cache-Control')).toBe('no-store')
    expect(await response.json()).toEqual(image)
    tunnel.receive(
      JSON.stringify({
        t: 'status',
        status: { localPhone: true, agents: {}, virtualPreview: false },
      }),
    )
    expect((await preview()).status).toBe(409)
    expect(opened).toEqual(['phonePreview'])
  } finally {
    tunnel.closed()
  }
})

test('new chats prefer this Android or a single online phone on desktop and iOS', async () => {
  const { automaticPhone, initialPhoneForChat } = await import('@/lib/agent/devices/phone')
  const store = runtimePresenceStore()
  const conn = 'new-chat'

  await store.claim(userId, 'p', conn, {
    conn,
    seenAt: Date.now(),
    status: { localPhone: true, agents: {} },
  })
  try {
    expect(await initialPhoneForChat(userId, 'android')).toBeUndefined()
    expect(await initialPhoneForChat(userId, 'android', 'other')).toBeUndefined()
    expect(await initialPhoneForChat(userId, 'api', 'p')).toBeUndefined()
    expect(await initialPhoneForChat(userId, 'ios')).toBe('p')
    expect(await initialPhoneForChat(userId, 'desktop')).toBe('p')
    extra = [{ ...device, deviceId: 'second' }]
    expect(await initialPhoneForChat(userId, 'desktop')).toBeUndefined()
    expect(await initialPhoneForChat(userId, 'android', 'p')).toBe('p')
    expect(await initialPhoneForChat(userId, 'android', 'second')).toBeUndefined()
    expect(await automaticPhone(session, userId)).toBe('p')
    const selection = async () => (await app.request(path)).json() as Promise<{ automaticDeviceId?: string }>

    expect((await selection()).automaticDeviceId).toBe('p')
    expect(updates).toHaveLength(0)
    session.phoneDisabled = true
    expect((await selection()).automaticDeviceId).toBeUndefined()
    delete session.phoneDisabled
    session.phoneDeviceId = 'second'
    expect((await selection()).automaticDeviceId).toBeUndefined()
    delete session.phoneDeviceId
    expect(await automaticPhone({ ...session, phoneDisabled: true }, userId)).toBeUndefined()
    expect(await automaticPhone({ ...session, phoneDeviceId: 'second' }, userId)).toBeUndefined()
    expect(await automaticPhone({ ...session, participantIds: ['guest'] }, userId)).toBeUndefined()
    await store.claim(userId, 'second', conn, {
      conn,
      seenAt: Date.now(),
      status: { localPhone: true, agents: {} },
    })
    expect(await automaticPhone(session, userId)).toBeUndefined()
    expect((await selection()).automaticDeviceId).toBeUndefined()
  } finally {
    await store.clear(userId, 'second', conn)
    await store.clear(userId, 'p', conn)
  }
})

test('pre-creation picker lists only phones paired to the caller', async () => {
  const response = await app.request(`/agent/phones?teamId=${teamId}`)

  expect(response.status).toBe(200)
  expect(await response.json()).toMatchObject({ phones: [{ deviceId: 'p', enabled: false }] })
})
