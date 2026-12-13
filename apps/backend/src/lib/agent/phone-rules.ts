import { randomUUID } from 'node:crypto'

import { ObjectId } from 'mongodb'

import { resolveConversationChatRuntime } from '@/lib/claude-code-preview/conversation-chat-route'
import { CRON_TIME_ZONE } from '@/lib/cron'
import { AppError } from '@/lib/errors'
import { logError } from '@/lib/observability'
import { redisEnabled } from '@/lib/redis'

import { upsertConversationShell } from './db/conversations'
import { agentConversations } from './db/shared'
import { pairedPhone } from './devices/phone'
import { getAgentDevice } from './devices/store'
import {
  isPhoneRuleTask,
  refreshPhoneEventSubscriptions,
  revokePhoneRuleCalls,
} from './phone-rule-state'
import { assertCanCreateTrigger } from './trigger-access'
import { agentTriggers } from './trigger-db'
import { changedBy, writeTrigger } from './trigger-history'
import { scheduleCronTrigger, unscheduleCronTrigger } from './trigger-scheduler'
import { deleteTrigger } from './trigger-service/delete'
import { assertTriggerCreationQuota } from './trigger-service/quota'
import { parseTriggerId } from './trigger-service/shared'
import { rollbackTriggerUpdate } from './trigger-service/update-rollback'

import type { PhoneEventCondition } from './phone-event-types'
import type { AgentTrigger, PhoneTriggerBinding } from './trigger-db-types'
import type { ClientSession } from 'mongodb'

type PhoneRuleCondition =
  PhoneEventCondition | { type: 'cron'; expression: string; timeZone: string }
type RuleConfig = {
  name: string
  instructions: string
  condition: PhoneRuleCondition
  enabled?: boolean
}
type Scope = { userId: string; teamId: string }
type Rule = AgentTrigger &
  Scope & {
    _id: ObjectId
    configRevision: number
    targetSessionId: string
    phone: PhoneTriggerBinding
  }

function serialize(rule: Rule) {
  const { _id, phone, targetSessionId, name, messageTemplate, enabled, createdAt, updatedAt } = rule

  return {
    id: _id.toHexString(),
    deviceId: phone.deviceId,
    sessionId: targetSessionId,
    name,
    instructions: messageTemplate,
    condition: phone.event ?? {
      type: 'cron' as const,
      expression: rule.cronExpression!,
      timeZone: rule.timeZone ?? CRON_TIME_ZONE,
    },
    enabled,
    createdAt: createdAt.toISOString(),
    updatedAt: updatedAt.toISOString(),
  }
}

function ruleFilter(scope: Scope) {
  return { ...scope, 'phone.deviceId': { $exists: true } }
}

async function getRule(scope: Scope, id: string): Promise<Rule> {
  const rule = await agentTriggers().findOne<Rule>({
    ...ruleFilter(scope),
    _id: parseTriggerId(id),
  })

  if (!rule) throw new AppError(404, 'not_found', 'Phone rule not found')

  return rule
}

async function assertPhone(userId: string, deviceId: string): Promise<void> {
  if (!pairedPhone(await getAgentDevice(userId, deviceId), userId))
    throw new AppError(409, 'phone_unavailable', 'This phone is no longer paired to your account')
}

function ruleCondition(deviceId: string, next: PhoneRuleCondition) {
  if (next.type === 'cron')
    return {
      triggerType: 'cron' as const,
      cronExpression: next.expression,
      timeZone: next.timeZone,
      phone: { deviceId },
    }

  return { triggerType: 'phone' as const, phone: { deviceId, event: next } }
}

function assertScheduler(trigger: Pick<AgentTrigger, 'enabled' | 'triggerType'>): void {
  if (trigger.enabled && trigger.triggerType === 'cron' && !redisEnabled())
    throw new AppError(
      409,
      'cron_unavailable',
      'Scheduled phone rules require the Trigger scheduler',
    )
}

export async function listPhoneRules(scope: Scope) {
  const rules = await agentTriggers()
    .find<Rule>(ruleFilter(scope))
    .sort({ createdAt: -1 })
    .toArray()

  return rules.map(serialize)
}

export async function createPhoneRule(scope: Scope, input: RuleConfig & { deviceId: string }) {
  const { deviceId, name, instructions, enabled = true } = input
  const now = new Date()
  const rule: Rule = {
    ...scope,
    ...ruleCondition(deviceId, input.condition),
    _id: new ObjectId(),
    targetSessionId: randomUUID(),
    name,
    messageTemplate: instructions,
    enabled,
    configRevision: 1,
    archiveEpoch: 0,
    createdAt: now,
    updatedAt: now,
  }
  const ruleId = rule._id.toHexString()

  assertScheduler(rule)
  await assertCanCreateTrigger(scope)
  await assertPhone(scope.userId, deviceId)
  if (rule.enabled) await assertTriggerCreationQuota(scope)
  const runtime = await resolveConversationChatRuntime(scope.teamId, null, {
    userId: scope.userId,
    runtime: 'codex',
  })
  const schedule = rule.enabled && rule.cronExpression

  if (schedule) await scheduleCronTrigger(ruleId, schedule, rule.timeZone, rule.configRevision)
  try {
    await writeTrigger({ after: rule, by: changedBy(scope) }, async (session) => {
      await upsertConversationShell(
        {
          ...scope,
          sessionId: rule.targetSessionId,
          title: name,
          firstMessage: instructions,
          source: 'phone.rule',
          agentRuntime: runtime.runtime,
          runtimeId: runtime.runtimeId,
          runtimeLabel: runtime.runtimeLabel,
          phoneRule: { id: ruleId, deviceId },
        },
        session,
      )
      await agentTriggers().insertOne(rule, { session })

      return true
    })
  } catch (error) {
    if (schedule) await prunePhoneCron(ruleId)
    throw error
  }
  await refreshPhoneEventSubscriptions(rule)

  return serialize(rule)
}

export async function updatePhoneRule(scope: Scope, id: string, input: Partial<RuleConfig>) {
  const rule = await getRule(scope, id)
  const { name, instructions, enabled, condition } = input

  if (condition && condition.type !== (rule.phone.event?.type ?? 'cron'))
    throw new AppError(400, 'invalid_request', 'Create a new rule to change the trigger type')
  const changes = {
    ...(name === undefined ? {} : { name }),
    ...(instructions === undefined ? {} : { messageTemplate: instructions }),
    ...(enabled === undefined ? {} : { enabled }),
    ...(condition ? ruleCondition(rule.phone.deviceId, condition) : {}),
    configRevision: rule.configRevision + 1,
    updatedAt: new Date(),
  }
  const next = { ...rule, ...changes }

  assertScheduler(next)
  if (enabled === true) {
    await assertPhone(scope.userId, rule.phone.deviceId)
    if (!rule.enabled) await assertTriggerCreationQuota(scope)
  }
  const written = await writeTrigger(
    { before: rule, after: next, by: changedBy(scope) },
    async (session) => {
      if (enabled === true) await pinRuleTask(rule, session)

      return (
        (
          await agentTriggers().updateOne(
            { _id: rule._id, configRevision: rule.configRevision },
            {
              $set: changes,
              ...(enabled === true ? { $unset: { executionAuthorizationError: '' } } : {}),
            },
            { session },
          )
        ).matchedCount === 1
      )
    },
  )

  if (!written)
    throw new AppError(
      409,
      'trigger_changed',
      'Phone rule changed concurrently; reload it and retry',
    )

  if (rule.enabled && !next.enabled) await revokePhoneRuleCalls(next)
  if (next.triggerType === 'cron') {
    try {
      await reconcilePhoneCron(rule._id)
    } catch (error) {
      if (!next.enabled) {
        // A leftover job sees the disabled row (or an old revision after re-enable).
        logError('agent.phone_rule.cron_unschedule_failed', error, { trigger_id: id })
      } else {
        await rollbackTriggerUpdate({
          _id: rule._id,
          triggerId: id,
          trigger: rule,
          updated: next,
          currentConfigRevision: rule.configRevision,
          reconcileCron: true,
        })
        throw error
      }
    }
  }
  await refreshPhoneEventSubscriptions(next)

  return serialize(next)
}

async function pinRuleTask(rule: Rule, session: ClientSession): Promise<void> {
  const filter = { userId: rule.userId, teamId: rule.teamId, sessionId: rule.targetSessionId }
  const task = await agentConversations().findOne(filter, { session })

  if (!task || !isPhoneRuleTask(task, rule))
    throw new AppError(409, 'invalid_target_session', 'The phone rule needs its private Codex Task')
  if (task.phoneDeviceId !== rule.phone.deviceId)
    await agentConversations().updateOne(
      filter,
      { $set: { phoneDeviceId: rule.phone.deviceId } },
      { session },
    )
}

// Mongo's revision is authoritative. Competing edits that write BullMQ out of
// order both converge on the latest row; old jobs also carry their revision.
async function reconcilePhoneCron(_id: ObjectId): Promise<void> {
  const id = _id.toHexString()
  let row = await agentTriggers().findOne({ _id })

  for (;;) {
    if (row?.enabled && row.cronExpression)
      await scheduleCronTrigger(id, row.cronExpression, row.timeZone, row.configRevision)
    else await unscheduleCronTrigger(id)
    const latest = await agentTriggers().findOne({ _id })

    if (row?.configRevision === latest?.configRevision) return
    row = latest
  }
}

async function prunePhoneCron(id: string): Promise<void> {
  await unscheduleCronTrigger(id).catch((error: unknown) => {
    logError('agent.phone_rule.cron_unschedule_failed', error, { trigger_id: id })
  })
}

export async function deletePhoneRule(scope: Scope, id: string): Promise<void> {
  const rule = await getRule(scope, id)

  await deleteTrigger(id, rule.userId)
}

export { dispatchPhoneEvent, phoneEventSubscriptions } from './phone-rule-events'
