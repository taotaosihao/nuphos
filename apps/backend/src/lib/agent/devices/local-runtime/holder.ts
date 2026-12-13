import { randomUUID } from 'node:crypto'

import { logEvent } from '@/lib/observability'

import { reportedAgentsKey } from '../agent-registry'

import { heldTunnels } from './held-tunnels'
import { phoneEvents } from './phone-events'
import { RUNTIME_PRESENCE_HEARTBEAT_MS, modelCatalogRecovered } from './presence'
import { desktopFrameSchema, holderChannel, parseJson } from './protocol'
import { streamRelay } from './stream-relay'

import type { RuntimeTunnel, TunnelConnection, TunnelHolderDeps } from './holder-types'
import type { BoxMetrics } from '../metrics-schema'
import type { HolderMessage, LocalRuntimeStatus } from './protocol'

export type { RuntimeTunnel, TunnelConnection, TunnelHolderDeps } from './holder-types'
export { closeTunnelsForRestart, connectedComputerCount } from './held-tunnels'

const DEFAULT_IDLE_TIMEOUT_MS = 15_000
const DEFAULT_CHANNEL_TIMEOUT_MS = 60_000

export const TUNNEL_CLOSE_SUPERSEDED = 4000
export const TUNNEL_CLOSE_IDLE = 4001
export const TUNNEL_CLOSE_REVOKED = 4003

export async function attachRuntimeTunnel(
  userId: string,
  deviceId: string,
  connection: TunnelConnection,
  deps: TunnelHolderDeps,
  /** The app holding this tunnel, from `x-atlas-client`; recorded on its presence. */
  client?: string,
): Promise<RuntimeTunnel> {
  const conn = randomUUID()
  const streams = new Map<string, Extract<HolderMessage, { t: 'open' }>>()
  const channel = holderChannel(userId, deviceId)
  const ids = { user_id: userId, device_id: deviceId }
  let status: LocalRuntimeStatus | undefined
  let recorded: string | undefined
  let metrics: BoxMetrics | undefined
  let metricsReceivedAt: number | undefined
  const heartbeatMs = deps.heartbeatMs ?? RUNTIME_PRESENCE_HEARTBEAT_MS
  let lastFrameAt = Date.now()
  let lastEchoAt = lastFrameAt
  let presenceAt = 0
  let steadyAt = Infinity // When this tunnel counts as steady, until it is told so once.
  let ended = false
  let heartbeat: ReturnType<typeof setInterval> | undefined
  let unsubscribe = () => {}

  const relay = streamRelay(deps.bus, streams, connection)
  const { toStream, toComputer, usedAt, openStreamOnDevice, revoke } = relay
  const current = () => ({
    conn,
    // Fixed for the life of this tunnel: what opened it, not what it reports.
    ...(client ? { client } : {}),
    ...(status ? { status } : {}),
    ...(metrics ? { metrics, metricsReceivedAt } : {}),
    usedAt: usedAt(),
    seenAt: Date.now(),
  })
  // The computer moves here on this tunnel's first frame; until then the old one serves (#3366).
  let claimed: Promise<unknown> | undefined
  const claim = () => {
    claimed = deps.presence.claim(userId, deviceId, conn, current()).then(async (previous) => {
      if (previous)
        await deps.bus.publish(
          channel,
          JSON.stringify({ t: 'supersede', conn, previous } satisfies HolderMessage),
        )
      if (ended) return
      deps.connectionChanged?.(userId, deviceId, true)
      steadyAt = Date.now() + 3 * heartbeatMs
    })

    return claimed
  }
  const refreshPresence = () =>
    (claimed ? deps.presence.put(userId, deviceId, current()) : claim())
      .then((updated) => {
        if (updated === false) shut(TUNNEL_CLOSE_IDLE, 'Device presence expired')
      })
      .catch(() => shut(TUNNEL_CLOSE_IDLE, 'Device presence unavailable'))

  // Any frame shows the computer is alive. A pong queued behind data arrives late,
  // so pongs alone would read a busy tunnel as silent.
  const sawFrame = () => {
    lastFrameAt = Date.now()
    if (lastFrameAt - presenceAt < heartbeatMs) return
    presenceAt = lastFrameAt
    void refreshPresence()
  }

  const noteReport = (reported: LocalRuntimeStatus) => {
    const recoveredModels = modelCatalogRecovered(status, reported)

    status = reported
    // Publish a recovered catalog before the picker reads it back.
    const agents = reportedAgentsKey(reported)

    if (deps.recordAgents && agents !== recorded) {
      const record = deps.recordAgents

      recorded = agents
      // Present first, then noted as seen: a Box never reads offline before it joined.
      void refreshPresence()
        .then(() => record(userId, deviceId, reported))
        .catch(() => {
          recorded = undefined
        })
    } else if (recoveredModels) void refreshPresence()
  }

  const end = () => {
    if (ended) return
    ended = true
    heldTunnels.delete(shut)
    clearInterval(heartbeat)
    heartbeat = undefined
    unsubscribe()
    for (const s of streams.keys())
      void toStream(s, { t: 'close', reason: 'The computer running this agent disconnected' })
    streams.clear()
    if (!claimed) return
    void deps.presence.clear(userId, deviceId, conn).catch(() => {})
    deps.connectionChanged?.(userId, deviceId, false)
  }
  // Every close is logged once with its reason, whichever side ended the tunnel, and the teams
  // whose streams it cut: a computer is in no team. Joined, since LogQL `| json` skips arrays.
  const cut = () => [...new Set([...streams.values()].map((s) => s.teamId))].join(',') || undefined
  const own = () => ({ team_ids: cut(), max_buffered_bytes: connection.backlog?.() })
  const logClosed = (code: number | undefined, reason: string, extra?: Record<string, unknown>) =>
    logEvent('info', 'agent.local_runtime.tunnel_closed', { ...ids, code, reason, ...extra })
  const shut = (code: number, reason: string) => {
    if (ended) return
    logClosed(code, reason, own())
    end()
    connection.close(code, reason)
  }

  const openStream = async (message: Extract<HolderMessage, { t: 'open' }>) => {
    // A session stop must also reach phone streams waiting on the membership check.
    if (message.phoneSession) streams.set(message.s, message)
    const allowed = await deps.isMember(message.actorId, message.teamId).catch(() => false)

    if (ended || (message.phoneSession && !streams.delete(message.s))) return
    openStreamOnDevice(message, allowed, deps.kind, userId, status)
  }

  const phone = phoneEvents(userId, deviceId, deps, (rules) => {
    if (!ended && rules) connection.send({ t: 'phone_rules', rules })
    if (!rules) shut(TUNNEL_CLOSE_IDLE, 'Phone subscriptions unavailable')
  })

  const onHolderMessage = (raw: string) => {
    const message = parseJson<HolderMessage>(raw)

    if (!message || ended) return
    if (message.t === 'phone_rules_changed') return void phone.refresh()
    switch (message.t) {
      case 'supersede':
        if (message.previous ? message.previous !== conn : message.conn === conn) return
        shut(TUNNEL_CLOSE_SUPERSEDED, 'Another connection took over this computer')

        return
      case 'revoke':
        shut(TUNNEL_CLOSE_REVOKED, 'This computer was disconnected from Nuphos')

        return
      case 'revoke-actor':
        revoke(message)

        return
      case 'ping':
        if (message.conn === conn) lastEchoAt = Date.now()

        return
      case 'metrics':
        if (message.conn === conn && Number.isFinite(message.leaseMs)) {
          const leaseMs = Math.min(12_000, Math.max(0, message.leaseMs))

          connection.send({ t: 'metrics', leaseMs })
        }

        return
      case 'open':
        if (message.conn === conn) void openStream(message)

        return
      case 'data':
        // Another tunnel of this computer hears it too and must not call it lost.
        if (!message.conn || message.conn === conn) toComputer(message.s, message.d)

        return
      case 'close':
        if (streams.delete(message.s)) connection.send({ t: 'close', s: message.s })
    }
  }

  unsubscribe = await deps.bus.subscribe(channel, onHolderMessage)
  // Ping the device directly so a slow Redis never reads as a dead device.
  heartbeat = setInterval(() => {
    if (Date.now() - lastFrameAt > (deps.idleTimeoutMs ?? DEFAULT_IDLE_TIMEOUT_MS))
      return shut(TUNNEL_CLOSE_IDLE, 'No frames from the computer')
    if (Date.now() - lastEchoAt > (deps.channelTimeoutMs ?? DEFAULT_CHANNEL_TIMEOUT_MS)) {
      // Only this tunnel ends; the bus replaces the shared subscription only if it is deaf too.
      deps.bus.reconnect?.()

      return shut(TUNNEL_CLOSE_IDLE, 'Device channel unavailable')
    }
    // A dark wake's tunnel falls silent in seconds; only one still answering can run agents.
    if (Date.now() >= steadyAt && Date.now() - lastFrameAt < 2 * heartbeatMs) {
      steadyAt = Infinity
      deps.connectionSteady?.(userId, deviceId)
    }
    // Saying how often lets the computer time out a silent tunnel in step with these pings.
    connection.send({ t: 'ping', every: heartbeatMs })
    void deps.bus
      .publish(channel, JSON.stringify({ t: 'ping', conn } satisfies HolderMessage))
      .catch(() => {})
  }, heartbeatMs)

  logEvent('info', 'agent.local_runtime.tunnel_opened', { ...ids, client })
  heldTunnels.add(shut)

  return {
    receive(raw) {
      if (ended) return
      const parsed = desktopFrameSchema.safeParse(parseJson(raw))

      if (!parsed.success) {
        // Paths only: the frame is the computer's own data.
        logEvent('warn', 'agent.local_runtime.frame_rejected', {
          ...ids,
          issues: parsed.error.issues.map((issue) => issue.path.join('.')).join(', '),
        })

        return
      }
      const frame = parsed.data

      switch (frame.t) {
        case 'phone_event':
          if (status?.localPhone) phone.receive(frame.event)
          break
        case 'metrics':
          metrics = frame.metrics
          metricsReceivedAt = Date.now()
          // This write is also the heartbeat, so a 5-second report adds none.
          presenceAt = metricsReceivedAt
          void refreshPresence()
          deps.recordMetrics?.(userId, deviceId, frame.metrics)
          break
        case 'status': {
          if (deps.kind === 'phone') {
            if (!frame.status.localPhone) return
            if (!status) void phone.refresh()
            status = phone.status(frame.status)
            presenceAt = Date.now()
            void refreshPresence()
            break
          }
          const reported = frame.status

          if (reported.localPhone) return

          noteReport(reported)
          break
        }
        case 'pong': // Answers the heartbeat; it counts as liveness like every other frame.
          break
        case 'dropped':
          // The old tunnel died on the computer's side; its close never reached us.
          logClosed(frame.code, frame.reason, { closed_by: 'desktop', silent_ms: frame.silentMs })
          break
        case 'opened':
          if (streams.has(frame.s)) void toStream(frame.s, { t: 'opened' })
          break
        case 'data':
          if (streams.has(frame.s)) void toStream(frame.s, { t: 'data', d: frame.d })
          break
        case 'close':
          if (streams.delete(frame.s))
            void toStream(frame.s, {
              t: 'close',
              ...(frame.code === undefined ? {} : { code: frame.code }),
              ...(frame.reason ? { reason: frame.reason } : {}),
            })
      }
      sawFrame()
    },
    closed(code, reason) {
      if (!ended) logClosed(code, reason || 'The connection closed', own())
      end()
    },
  }
}
