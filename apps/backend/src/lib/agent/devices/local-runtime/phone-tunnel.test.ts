import { expect, test } from 'bun:test'

import { createLocalTunnelBus } from './bus'
import { attachRuntimeTunnel } from './holder'
import { createMemoryPresenceStore } from './presence'
import { holderChannel } from './protocol'
import { DeviceRuntimeSocket } from './socket'

import type { BackendFrame } from './protocol'

test('a paired phone accepts only its owner’s phone stream, without an agent', async () => {
  const deps = { bus: createLocalTunnelBus(), presence: createMemoryPresenceStore() }
  const target = {
    userId: 'owner',
    deviceId: 'phone',
    actorId: 'owner',
    teamId: 'team',
    purpose: 'phone',
    phoneSession: 'one',
  } as const
  const frames: BackendFrame[] = []
  const tunnel = await attachRuntimeTunnel(
    'owner',
    'phone',
    {
      send(frame) {
        frames.push(frame)
        if (frame.t === 'open') tunnel.receive(JSON.stringify({ t: 'opened', s: frame.s }))
        if (frame.t === 'data') tunnel.receive(JSON.stringify(frame))
      },
      close: () => {
        throw new Error('Unexpected tunnel close')
      },
    },
    { ...deps, kind: 'phone', isMember: () => Promise.resolve(true) },
  )
  const socket = new DeviceRuntimeSocket(target, deps)

  try {
    tunnel.receive(
      JSON.stringify({ t: 'status', status: { agents: {}, localPhone: true, localExec: true } }),
    )
    await Bun.sleep(5)
    expect((await deps.presence.get('owner', 'phone'))?.status).toEqual({
      localPhone: true,
      agents: {},
    })
    for (const other of [
      { actorId: 'other' },
      { purpose: 'transport' as const },
      { purpose: 'exec' as const },
    ]) {
      const denied = new DeviceRuntimeSocket({ ...target, ...other }, deps)
      const closed = new Promise<number | undefined>((resolve) =>
        denied.addEventListener('close', (event) => resolve(event.code)),
      )

      await denied.connect()
      expect(await closed).toBe(4400)
    }
    expect(frames).toHaveLength(0)
    const reply = new Promise<unknown>((resolve) =>
      socket.addEventListener('message', (event) => resolve(event.data)),
    )

    socket.addEventListener('open', () => socket.send('status'))
    await socket.connect()
    expect(await reply).toBe('status')
    const stop = (phoneSession: string) =>
      deps.bus.publish(
        holderChannel('owner', 'phone'),
        JSON.stringify({ t: 'revoke-actor', actorId: 'owner', teamId: 'team', phoneSession }),
      )

    await stop('other')
    await Bun.sleep(5)
    expect(socket.readyState).toBe(1)
    await stop('one')
    await Bun.sleep(5)
    expect(socket.readyState).toBe(3)
    expect(frames.map((f) => f.t)).toEqual(['open', 'data', 'close'])
  } finally {
    socket.close()
    tunnel.closed()
  }
})

test('stop during membership lookup prevents a pending phone stream from opening', async () => {
  const bus = createLocalTunnelBus()
  const presence = createMemoryPresenceStore()
  const frames: BackendFrame[] = []
  let release!: (allowed: boolean) => void
  const pending = new Promise<boolean>((resolve) => {
    release = resolve
  })
  const tunnel = await attachRuntimeTunnel(
    'owner',
    'phone',
    {
      send: (frame) => {
        frames.push(frame)
      },
      close: () => {
        throw new Error('Unexpected close')
      },
    },
    { bus, presence, kind: 'phone', isMember: () => pending },
  )
  const channel = holderChannel('owner', 'phone')

  try {
    tunnel.receive(JSON.stringify({ t: 'status', status: { localPhone: true, agents: {} } }))
    await Bun.sleep(5)
    const conn = (await presence.get('owner', 'phone'))?.conn

    expect(conn).toBeDefined()
    await bus.publish(
      channel,
      JSON.stringify({
        t: 'open',
        s: 'stream',
        actorId: 'owner',
        teamId: 'team',
        conn,
        purpose: 'phone',
        phoneSession: 'one',
      }),
    )
    await bus.publish(
      channel,
      JSON.stringify({ t: 'revoke-actor', actorId: 'owner', teamId: 'team', phoneSession: 'one' }),
    )
    await Bun.sleep(5)
    release(true)
    await Bun.sleep(5)
    expect(frames).toEqual([{ t: 'close', s: 'stream' }])
  } finally {
    tunnel.closed()
  }
})

test('two phones route independently and a disconnect cannot redirect a call', async () => {
  const deps = { bus: createLocalTunnelBus(), presence: createMemoryPresenceStore() }
  const delivered: string[] = []
  const attach = async (deviceId: string) => {
    const tunnel = await attachRuntimeTunnel(
      'owner',
      deviceId,
      {
        send(frame) {
          if (frame.t === 'open') tunnel.receive(JSON.stringify({ t: 'opened', s: frame.s }))
          if (frame.t === 'data') {
            delivered.push(`${deviceId}/${frame.d}`)
            tunnel.receive(JSON.stringify(frame))
          }
        },
        close() {
          throw new Error('Unexpected disconnect')
        },
      },
      { ...deps, kind: 'phone', isMember: () => Promise.resolve(true) },
    )

    tunnel.receive(JSON.stringify({ t: 'status', status: { agents: {}, localPhone: true } }))

    return tunnel
  }
  const send = async (deviceId: string, command: string) => {
    const socket = new DeviceRuntimeSocket(
      {
        userId: 'owner',
        actorId: 'owner',
        teamId: 'team',
        deviceId,
        purpose: 'phone',
        phoneSession: 's',
      },
      deps,
    )
    const result = new Promise<unknown>((resolve) => {
      socket.addEventListener('open', () => socket.send(command))
      socket.addEventListener('message', (event) => resolve(event.data))
      socket.addEventListener('close', () => resolve('offline'))
    })

    await socket.connect()

    return result.finally(() => socket.close())
  }
  const a = await attach('A')
  const b = await attach('B')

  try {
    expect(await send('A', '128×36')).toBe('128×36')
    expect(await send('B', '10+2')).toBe('10+2')
    a.closed()
    await Bun.sleep(5)
    expect(await send('A', 'back')).toBe('offline')
    expect(delivered).toEqual(['A/128×36', 'B/10+2'])
  } finally {
    a.closed()
    b.closed()
  }
})

test('only authenticated phone tunnels subscribe and forward bounded event metadata', async () => {
  const bus = createLocalTunnelBus()
  const presence = createMemoryPresenceStore()
  const events: unknown[] = []
  const frames: BackendFrame[] = []
  const display = { type: 'display', state: 'unlock' } as const
  let packages = ['test.app']
  const attach = (kind?: 'phone') =>
    attachRuntimeTunnel(
      'owner',
      'p',
      {
        send: (frame) => {
          frames.push(frame)
        },
        close: () => {
          throw new Error('unexpected close')
        },
      },
      {
        kind,
        bus,
        presence,
        isMember: () => Promise.resolve(true),
        phoneEventSubscriptions: () =>
          Promise.resolve({ charging: [true], notificationPackages: packages, events: [display] }),
        dispatchPhoneEvent: (owner, device, event) =>
          Promise.resolve(events.push({ owner, device, event })),
      },
    )
  const event = { type: 'notification', id: 'id-1', packageName: 'test.app' }
  const unlocked = { ...display, id: 'id-2' }

  for (const kind of [undefined, 'phone'] as const) {
    const tunnel = await attach(kind)

    try {
      const emit = (data: unknown) =>
        tunnel.receive(JSON.stringify({ t: 'phone_event', event: data }))

      emit(event)
      tunnel.receive(JSON.stringify({ t: 'status', status: { localPhone: true, agents: {} } }))
      await Bun.sleep(5)
      emit({ ...event, text: 'must never cross the tunnel' })
      emit(event)
      emit(unlocked)
      if (!kind) {
        expect(events).toEqual([])
        expect(frames).toEqual([])
        continue
      }
      expect(events).toEqual([
        { owner: 'owner', device: 'p', event },
        { owner: 'owner', device: 'p', event: unlocked },
      ])
      packages = []
      await bus.publish(holderChannel('owner', 'p'), JSON.stringify({ t: 'phone_rules_changed' }))
      await Bun.sleep(5)
      expect(frames).toEqual([
        { t: 'phone_rules', rules: { charging: [true], notificationPackages: ['test.app'], events: [display] } },
        { t: 'phone_rules', rules: { charging: [true], notificationPackages: [], events: [display] } },
      ])
    } finally {
      tunnel.closed()
    }
  }
})
