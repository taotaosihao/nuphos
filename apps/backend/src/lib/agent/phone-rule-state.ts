import { ObjectId } from 'mongodb'

import { logError } from '@/lib/observability'

import { tunnelBus } from './devices/local-runtime/bus'
import { holderChannel } from './devices/local-runtime/protocol'
import { privatePhoneSession } from './devices/phone'
import { agentTriggers } from './trigger-db'

import type { AgentConversation } from './db/shared'
import type { AgentTrigger, PhoneRuleRun } from './trigger-db-types'

export function isPhoneRuleTask(
  task: AgentConversation,
  rule: Pick<AgentTrigger, '_id' | 'userId' | 'teamId' | 'targetSessionId'>,
): boolean {
  return (
    !task.avatar &&
    privatePhoneSession(task, rule.userId) &&
    task.teamId === rule.teamId &&
    task.sessionId === rule.targetSessionId &&
    task.phoneRuleId === rule._id?.toHexString() &&
    task.agentRuntime === 'codex'
  )
}

export async function phoneRuleDeviceId(
  ruleId: string,
  sessionId: string,
  userId: string,
  teamId: string,
): Promise<string | undefined> {
  if (!ObjectId.isValid(ruleId)) return
  const rule = await agentTriggers().findOne(
    { _id: new ObjectId(ruleId), targetSessionId: sessionId, userId, teamId },
    { projection: { phone: 1 } },
  )

  return rule?.phone?.deviceId
}

export async function activePhoneRule({
  ruleId,
  revision,
  sessionId,
  userId,
  teamId,
  deviceId,
}: PhoneRuleRun & {
  sessionId: string
  userId: string
  teamId: string
  deviceId: string
}): Promise<boolean> {
  if (!ObjectId.isValid(ruleId)) return false

  return Boolean(
    await agentTriggers().findOne(
      {
        _id: new ObjectId(ruleId),
        configRevision: revision,
        targetSessionId: sessionId,
        userId,
        teamId,
        'phone.deviceId': deviceId,
        enabled: true,
      },
      { projection: { _id: 1 } },
    ),
  )
}

export async function refreshPhoneEventSubscriptions(
  rule: Pick<AgentTrigger, 'userId' | 'phone'>,
): Promise<void> {
  if (!rule.phone?.event) return
  const { deviceId } = rule.phone

  try {
    await tunnelBus().publish(
      holderChannel(rule.userId, deviceId),
      JSON.stringify({ t: 'phone_rules_changed' }),
    )
  } catch (error) {
    logError('agent.phone_rule.subscription_refresh_failed', error, { device_id: deviceId })
  }
}

export async function revokePhoneRuleCalls(
  rule: Pick<AgentTrigger, 'userId' | 'teamId' | 'targetSessionId' | 'phone'>,
): Promise<void> {
  if (!rule.phone || !rule.teamId || !rule.targetSessionId) return
  const { deviceId } = rule.phone

  try {
    await tunnelBus().publish(
      holderChannel(rule.userId, deviceId),
      JSON.stringify({
        t: 'revoke-actor',
        actorId: rule.userId,
        teamId: rule.teamId,
        phoneSession: rule.targetSessionId,
      }),
    )
  } catch (error) {
    logError('agent.phone_rule.revoke_failed', error, { device_id: deviceId })
  }
}
