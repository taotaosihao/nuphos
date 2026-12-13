import { afterAll, beforeAll, describe, expect, test } from 'bun:test'
import { ObjectId } from 'mongodb'

import { config } from '@/config'
import { closeDb, connectDb } from '@/lib/db'
import { teams } from '@/lib/identity/shared'
import { closeRedis } from '@/lib/redis'

import { getConversationBySessionId } from './db/conversations'
import { agentConversations } from './db/shared'
import { desktopFrameSchema } from './devices/local-runtime/protocol'
import { agentDevices } from './devices/store'
import { clearPendingUserMessages, enqueuePendingUserMessage } from './pending-messages'
import { listPendingUserMessages } from './pending-queue'
import { activePhoneRule } from './phone-rule-state'
import {
  createPhoneRule,
  deletePhoneRule,
  dispatchPhoneEvent,
  phoneEventSubscriptions,
  updatePhoneRule,
} from './phone-rules'
import { startQueuedTurn } from './queued-turn'
import { agentTriggers } from './trigger-db'
import { triggerHistory } from './trigger-history'
import { deleteTrigger } from './trigger-service/delete'
import { getTrigger } from './trigger-service/read'
import { installTurnRunner, resetTurnRunner } from './turn-runner'
import { usageNames } from './usage-names'

import type { TriggerRunParams } from './turn-runner'
import type { UsageQueryRow } from './usage-query'

const teamId = new ObjectId()
const ownerId = new ObjectId()
const owner = { userId: ownerId.toHexString(), teamId: teamId.toHexString() }
const deviceId = 'phone-for-rules'
const packageName = 'ai.nuphos.test'
const previousRuntime = config.claudeCodePreview.codexDevelopmentRuntimeEndpoint
let rule: Awaited<ReturnType<typeof createPhoneRule>>

function sendNotification(id: string) {
  const frame = desktopFrameSchema.parse({
    t: 'phone_event',
    event: { id, type: 'notification', packageName },
  })

  if (frame.t !== 'phone_event') throw new Error('Expected a phone event')

  return dispatchPhoneEvent(owner.userId, deviceId, frame.event)
}

describe.skipIf(!process.env.TEST_MONGODB_URI)('phone rule admission', () => {
  beforeAll(async () => {
    await connectDb()
    config.claudeCodePreview.codexDevelopmentRuntimeEndpoint = {
      url: 'ws://127.0.0.1:1/acp',
      authKey: 'test',
    }
    const now = new Date()

    await teams().insertOne({
      _id: teamId,
      ownerID: ownerId,
      name: 'Phone rule workspace',
      avatarUrl: '',
      contactEmails: [],
      members: [{ userId: ownerId, role: 'ADMINISTRATOR', joinedAt: now }],
      createdAt: now,
      updatedAt: now,
    })
    await agentDevices().insertOne({
      userId: owner.userId,
      deviceId,
      label: 'Phone',
      platform: 'android',
      kind: 'phone',
      allowLocalExec: false,
      credentialHash: owner.userId,
      createdAt: now,
      updatedAt: now,
    })
    rule = await createPhoneRule(owner, {
      deviceId,
      name: 'Notification test',
      condition: { type: 'notification', packageName, cooldownSeconds: 60 },
      instructions: 'Summarize the test notification.',
    })
  })

  afterAll(async () => {
    resetTurnRunner()
    config.claudeCodePreview.codexDevelopmentRuntimeEndpoint = previousRuntime
    if (rule) {
      await deleteTrigger(rule.id, owner.userId)
      await clearPendingUserMessages(owner.userId, rule.sessionId)
    }
    await agentConversations().deleteMany(owner)
    await triggerHistory().deleteMany(owner)
    await agentDevices().deleteMany({ userId: owner.userId, deviceId })
    await teams().deleteOne({ _id: teamId })
    await closeDb()
    await closeRedis()
  })

  test('keeps the private Task fixed and expires queued notifications when the rule is disabled', async () => {
    const started: TriggerRunParams[] = []

    installTurnRunner({
      claimAgentRunOrEnqueue: async ({ userId, sessionId, message }) => {
        const parked = await enqueuePendingUserMessage(userId, sessionId, message)

        return { mode: parked ? 'queued' : 'dropped' }
      },
      claimAgentRunForSession: async () => () => {},
      hasActiveAgentRunForSession: async () => false,
      runAgentForTrigger: async (params) => {
        started.push(params)

        return { status: 'completed' }
      },
    })

    expect(await getConversationBySessionId(rule.sessionId)).toMatchObject({
      ...owner,
      phoneDeviceId: deviceId,
      phoneRuleId: rule.id,
      generalAccess: 'none',
      agentRuntime: 'codex',
    })
    await expect(getTrigger(rule.id, owner)).rejects.toMatchObject({ status: 404 })
    expect(await phoneEventSubscriptions(owner.userId, deviceId)).toEqual({
      notificationPackages: [packageName],
      charging: [],
    })

    // Concurrent duplicates and another event inside the cooldown only park one turn.
    const queue = () => listPendingUserMessages(owner.userId, rule.sessionId)

    await Promise.all([
      sendNotification('first'),
      sendNotification('first'),
      sendNotification('burst'),
    ])
    expect(await queue()).toHaveLength(1)
    await updatePhoneRule(owner, rule.id, { enabled: false })
    expect(await phoneEventSubscriptions(owner.userId, deviceId)).toEqual({
      notificationPackages: [],
      charging: [],
    })
    await updatePhoneRule(owner, rule.id, { enabled: true })
    await startQueuedTurn(owner.userId, rule.sessionId)
    expect(await queue()).toHaveLength(0)
    expect(started).toHaveLength(0)

    // Time passing since the accepted notification cannot revive either recorded event.
    await agentTriggers().updateOne(
      { _id: new ObjectId(rule.id) },
      { $set: { lastPhoneEventAt: new Date(0) } },
    )
    await Promise.all([sendNotification('first'), sendNotification('burst')])
    expect(await queue()).toHaveLength(0)
    await sendNotification('fresh')
    await startQueuedTurn(owner.userId, rule.sessionId)
    expect(started).toHaveLength(1)
    expect(started[0]).toMatchObject({
      sessionId: rule.sessionId,
      origin: 'trigger',
      activePhoneRule: { ruleId: rule.id, revision: 3 },
    })
    const binding = { ...owner, deviceId, sessionId: rule.sessionId, ruleId: rule.id }

    expect(await activePhoneRule({ ...binding, revision: 1 })).toBe(false)
    expect(await activePhoneRule({ ...binding, revision: 3 })).toBe(true)
    const usageRow = { keys: { trigger: rule.id } } as UsageQueryRow
    const lookup = (userId: string) =>
      usageNames(owner.teamId, { userId, teamRole: 'ADMINISTRATOR' }, ['trigger'], [usageRow])

    expect(await lookup(owner.userId)).toEqual({ trigger: { [rule.id]: rule.name } })
    expect(await lookup(new ObjectId().toHexString())).toEqual({ trigger: {} })
    await deletePhoneRule(owner, rule.id)
    const history = await getConversationBySessionId(rule.sessionId)

    expect(history).toMatchObject({ phoneRuleId: rule.id, generalAccess: 'none' })
    expect(history?.phoneDeviceId).toBeUndefined()
    expect(await activePhoneRule({ ...binding, revision: 3 })).toBe(false)

    // A Wi-Fi rule gets its own private Task and only the selected SSID can wake it.
    const wifi = { type: 'wifi', connected: true, ssid: 'Test wifi' } as const

    rule = await createPhoneRule(owner, {
      deviceId,
      name: 'Wi-Fi test',
      instructions: 'Report the connection.',
      condition: wifi,
    })
    expect(rule.sessionId).not.toBe(binding.sessionId)
    expect(await phoneEventSubscriptions(owner.userId, deviceId)).toEqual({
      notificationPackages: [],
      charging: [],
      events: [wifi],
    })
    await dispatchPhoneEvent(owner.userId, deviceId, { ...wifi, id: 'other', ssid: 'Other' })
    expect(await queue()).toHaveLength(0)
    await dispatchPhoneEvent(owner.userId, deviceId, { ...wifi, id: 'joined' })
    expect(await queue()).toHaveLength(1)
    await startQueuedTurn(owner.userId, rule.sessionId)
    expect(started[1]).toMatchObject({
      sessionId: rule.sessionId,
      activePhoneRule: { ruleId: rule.id, revision: 1 },
    })
  })
})
