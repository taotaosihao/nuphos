import { createHash } from 'node:crypto'

import { ObjectId } from 'mongodb'

import { withTransaction } from '@/lib/db'
import { AppError } from '@/lib/errors'
import { logError } from '@/lib/observability'

import { agentTriggers, phoneEventDeliveries } from './trigger-db'
import { fireTrigger } from './trigger-executor'
import { TRIGGER_PAUSED } from './trigger-executor-authorization'
import { isDuplicateKeyError } from './trigger-service/shared'

import type {
  PhoneEvent,
  PhoneEventCondition,
  PhoneEventSubscription,
  PhoneSubscriptions,
} from './phone-event-types'
import type { AgentTrigger } from './trigger-db-types'
import type { Filter } from 'mongodb'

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
    .find(eventRules(userId, deviceId), { projection: { 'phone.event': 1, configRevision: 1 } })
    .toArray()

  return phoneEventSelectors(rules)
}

export function phoneEventSelectors(
  rules: Pick<AgentTrigger, '_id' | 'phone' | 'configRevision'>[],
): PhoneSubscriptions {
  const packages = new Set<string>()
  const charging = new Set<boolean>()
  const events = new Map<string, PhoneEventSubscription>()

  for (const rule of rules) {
    const event = rule.phone?.event

    if (!event) continue
    if (event.type === 'notification') {
      packages.add(event.packageName)
    } else if (event.type === 'charging') {
      charging.add(event.charging)
    } else if (event.type === 'geofence') {
      if (!rule._id || !rule.configRevision) continue
      const ruleId = rule._id.toHexString()

      events.set(ruleId, { ...event, ruleId, revision: rule.configRevision })
    } else {
      events.set(JSON.stringify(event), event)
    }
  }

  return {
    notificationPackages: [...packages].sort((a, b) => a.localeCompare(b)),
    charging: [...charging].sort((a, b) => Number(a) - Number(b)),
    ...(events.size > 0 && { events: [...events.values()] }),
  }
}

function anyOrNamed(field: string, value: string | undefined) {
  const any = { [field]: { $exists: false } }

  return value === undefined ? any : { $or: [any, { [field]: value }] }
}

export function phoneEventRuleSelector(event: PhoneEvent): Filter<AgentTrigger> {
  const type = { 'phone.event.type': event.type }

  switch (event.type) {
    case 'notification':
    case 'app_open':
      return { ...type, 'phone.event.packageName': event.packageName }
    case 'charging':
      return { ...type, 'phone.event.charging': event.charging }
    case 'wifi':
      return { ...type, 'phone.event.connected': event.connected, ...anyOrNamed('phone.event.ssid', event.ssid) }
    case 'bluetooth':
      return {
        ...type,
        'phone.event.connected': event.connected,
        ...anyOrNamed('phone.event.deviceName', event.deviceName),
      }
    case 'headset':
      return { ...type, 'phone.event.plugged': event.plugged }
    case 'battery':
      return { ...type, 'phone.event.percent': event.percent, 'phone.event.direction': event.direction }
    case 'display':
      return { ...type, 'phone.event.state': event.state }
    case 'geofence':
      return {
        ...type,
        _id: new ObjectId(event.ruleId),
        configRevision: event.revision,
        'phone.event.entering': event.entering,
      }
  }
}

export async function dispatchPhoneEvent(
  userId: string,
  deviceId: string,
  event: PhoneEvent,
): Promise<void> {
  const rules = await agentTriggers()
    .find<EventRule>({ ...eventRules(userId, deviceId), ...phoneEventRuleSelector(event) })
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
