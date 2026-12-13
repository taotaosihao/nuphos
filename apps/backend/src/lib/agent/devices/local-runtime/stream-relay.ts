import { streamChannel } from './protocol'

import type { TunnelBus } from './bus'
import type { TunnelConnection } from './holder-types'
import type { HolderMessage, LocalRuntimeStatus, StreamMessage } from './protocol'

/**
 * Stream frames cross Redis pub/sub, which keeps nothing for a side that is not
 * listening. A frame that reached nobody is lost, so its stream ends on both
 * sides: the runtime sees its connection close and resends what still waits for
 * an answer, instead of waiting on a reply that will never come.
 *
 * The computer is in use while data moves on a stream other than a status read (`control`).
 */
export function streamRelay(
  bus: TunnelBus,
  streams: Map<string, Extract<HolderMessage, { t: 'open' }>>,
  connection: Pick<TunnelConnection, 'send'>,
) {
  const publish = (s: string, message: StreamMessage) =>
    bus.publish(streamChannel(s), JSON.stringify(message)).catch(() => 0)
  let usedAt = Date.now()
  const use = (s: string) => {
    const purpose = streams.get(s)?.purpose

    if (purpose && purpose !== 'control') usedAt = Date.now()
  }

  const toStream = async (s: string, message: StreamMessage): Promise<void> => {
    if (message.t === 'data') use(s)
    if ((await publish(s, message)) > 0 || !streams.delete(s)) return
    connection.send({ t: 'close', s })
  }

  return {
    /** To the backend side; the computer's side ends if nobody received it. */
    toStream,
    revoke: (message: Extract<HolderMessage, { t: 'revoke-actor' }>) => {
      for (const [s, { actorId, teamId, phoneSession }] of streams)
        if (
          actorId === message.actorId &&
          (message.teamId ?? teamId) === teamId &&
          (!message.phoneSession || message.phoneSession === phoneSession)
        ) {
          streams.delete(s)
          connection.send({ t: 'close', s })
          void toStream(s, {
            t: 'close',
            code: 4003,
            reason: message.phoneSession
              ? 'Phone control stopped'
              : 'Your access to this computer was removed',
          })
        }
    },
    openStreamOnDevice: (
      message: Extract<HolderMessage, { t: 'open' }>,
      allowed: boolean,
      kind: 'phone' | undefined,
      userId: string,
      status?: LocalRuntimeStatus,
    ) => {
      const phone = kind === 'phone'

      if (
        phone !== ['phone', 'phonePreview', 'phoneAutomation'].includes(message.purpose) ||
        (message.purpose === 'phonePreview' && !status?.virtualPreview) ||
        (phone && (message.actorId !== userId || !status?.localPhone))
      ) {
        void toStream(message.s, { t: 'close', code: 4400, reason: 'Unsupported device stream' })

        return
      }
      if (!allowed) {
        void toStream(message.s, { t: 'close', reason: 'You are not in this team' })

        return
      }
      streams.set(message.s, message)
      connection.send({
        t: 'open',
        s: message.s,
        purpose: message.purpose,
        provider: message.provider,
        ...(message.instanceId ? { instanceId: message.instanceId } : {}),
      })
    },
    /** To the computer; a stream already ended here tells the backend side, which may not know. */
    toComputer: (s: string, d: string): void => {
      use(s)
      if (streams.has(s)) connection.send({ t: 'data', s, d })
      else void publish(s, { t: 'close', code: 1006, reason: 'A message on this stream was lost' })
    },
    /** When the computer was last used, or the tunnel opened. */
    usedAt: () => usedAt,
  }
}
