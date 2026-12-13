import { ObjectId } from 'mongodb'

import { logEvent } from '@/lib/observability'

import { getConversationBySessionId } from './db'
import { pairedPhone } from './devices/phone'
import { getAgentDevice } from './devices/store'
import { isPhoneRuleTask } from './phone-rule-state'
import { agentTriggers } from './trigger-db'
import { triggerIdOf } from './trigger-missed-runs'

import type { PendingUserMessage } from './pending-messages'
import type { PhoneRuleRun } from './trigger-db-types'

type Deps = {
  archived: (sessionId: string) => Promise<boolean>
  live: (triggerId: string, sessionId: string, phoneRule?: PhoneRuleRun) => Promise<boolean>
}

const deps: Deps = {
  archived: async (sessionId) => Boolean((await getConversationBySessionId(sessionId))?.archivedAt),
  live: async (triggerId, sessionId, phoneRule) => {
    const trigger = await agentTriggers().findOne(
      {
        _id: new ObjectId(triggerId),
        targetSessionId: sessionId,
        enabled: true,
        ...(phoneRule
          ? { configRevision: phoneRule.revision, phone: { $exists: true } }
          : { phone: { $exists: false } }),
      },
      { projection: { _id: 1, targetSessionId: 1, teamId: 1, userId: 1, phone: 1 } },
    )

    if (!phoneRule) return Boolean(trigger)
    if (!trigger?.phone) return false
    const task = await getConversationBySessionId(sessionId)
    const { deviceId } = trigger.phone

    return Boolean(
      task &&
      isPhoneRuleTask(task, trigger) &&
      task.phoneDeviceId === deviceId &&
      pairedPhone(await getAgentDevice(trigger.userId, deviceId), trigger.userId),
    )
  },
}

/** Drop stale Trigger deliveries without affecting human or other resource messages. */
export async function liveTriggerMessages(
  sessionId: string,
  messages: PendingUserMessage[],
  check: Deps = deps,
): Promise<PendingUserMessage[]> {
  if (!messages.some((message) => message.phoneRule || triggerIdOf(message))) return messages
  const archived = await check.archived(sessionId)
  const kept: PendingUserMessage[] = []

  for (const message of messages) {
    const id = triggerIdOf(message)
    const { phoneRule } = message

    if (phoneRule && phoneRule.ruleId !== id) continue
    if (!id || (!archived && (await check.live(id, sessionId, phoneRule)))) kept.push(message)
    else
      logEvent('info', 'agent.trigger_fire.dropped', {
        session_id: sessionId,
        trigger_id: id,
        reason: archived ? 'task_archived' : 'trigger_inactive', // Deleted, disabled or moved to another Task.
      })
  }

  return kept
}
