import { createHash } from 'node:crypto'

import { withTransaction } from '@/lib/db'
import { AppError } from '@/lib/errors'
import { logError } from '@/lib/observability'

import { agentTriggers, phoneEventDeliveries } from './trigger-db'
import { fireTrigger } from './trigger-executor'
import { TRIGGER_PAUSED } from './trigger-executor-authorization'
import { isDuplicateKeyError } from './trigger-service/shared'

import type { PhoneEvent, PhoneSubscriptions } from './devices/local-runtime/control-frames'
import type { AgentTrigger, PhoneEventCondition } from './trigger-db-types'
import type { ObjectId } from 'mongodb'

type EventRule = AgentTrigger & { _id: ObjectId; phone: { event: PhoneEventCondition } }

const eventRules = (userId: string, deviceId: string) => ({
  userId,
  'phone.deviceId': deviceId,
  triggerType: 'phone' as const,
  enabled: true,
})

/** Return only the event selectors the connected phone needs. */
export async function phoneEventSubscriptions(
  userId: string,
  deviceId: string,
): Promise<PhoneSubscriptions> {
  const rules = await agentTriggers()
    .find(eventRules(userId, deviceId), { projection: { 'phone.event': 1 } })
    .toArray()
  const packages = new Set<string>()
  const charging = new Set<boolean>()

  for (const rule of rules) {
    const event = rule.phone?.event

    if (event?.type === 'notification') packages.add(event.packageName)
    if (event?.type === 'charging') charging.add(event.charging)
  }

  return {
    notificationPackages: [...packages].sort((a, b) => a.localeCompare(b)),
    charging: [...charging].sort((a, b) => Number(a) - Number(b)),
  }
}

export async function dispatchPhoneEvent(
  userId: string,
  deviceId: string,
  event: PhoneEvent,
): Promise<void> {
  const rules = await agentTriggers()
    .find<EventRule>({
      ...eventRules(userId, deviceId),
      'phone.event.type': event.type,
      ...(event.type === 'notification'
        ? { 'phone.event.packageName': event.packageName }
        : { 'phone.event.charging': event.charging }),
    })
    .toArray()

  const fireId = createHash('sha256').update(deviceId).update('\0').update(event.id).digest('hex')

  await Promise.all(
    rules.map(async (rule) => {
      const triggerId = rule._id.toHexString()
      const failed = (error: unknown) => {
        logError('agent.phone_rule.delivery_failed', error, { trigger_id: triggerId })
      }

      try {
        if (!(await claimPhoneEvent(rule, fireId, rule.phone.event))) return
        const { run } = await fireTrigger(rule, undefined, { runKind: 'event', fireId })

        void run.catch(failed)
      } catch (error) {
        if (!(error instanceof AppError && TRIGGER_PAUSED.has(error.code))) failed(error)
      }
    }),
  )
}

/**
 * Claim a delivery once across replicas and restarts. A notification inside
 * the cooldown is remembered too, so replay cannot wake it after the window.
 */
async function claimPhoneEvent(
  rule: AgentTrigger & { _id: ObjectId },
  fireId: string,
  condition: PhoneEventCondition,
): Promise<boolean> {
  const now = new Date()
  const _id = rule._id
  const live = { _id, configRevision: rule.configRevision, enabled: true }
  let claimed = false

  try {
    await withTransaction(async (session) => {
      claimed = false
      const current = await agentTriggers().findOne(live, { session, projection: { _id: 1 } })

      if (!current) return
      await phoneEventDeliveries().insertOne(
        { _id: `${_id.toHexString()}:${fireId}`, triggerId: _id },
        { session },
      )
      const cutoff =
        condition.type === 'notification'
          ? new Date(now.getTime() - condition.cooldownSeconds * 1000)
          : undefined
      const result = await agentTriggers().updateOne(
        {
          ...live,
          ...(cutoff
            ? {
                $or: [
                  { lastPhoneEventAt: { $exists: false } },
                  { lastPhoneEventAt: { $lte: cutoff } },
                ],
              }
            : {}),
        },
        { $max: { lastPhoneEventAt: now } },
        { session },
      )

      claimed = result.matchedCount === 1
    })
  } catch (error) {
    if (isDuplicateKeyError(error)) return false
    throw error
  }

  return claimed
}
