import { z } from 'zod'

import { agentConversations } from '@/lib/agent/db'
import { tunnelBus } from '@/lib/agent/devices/local-runtime/bus'
import { runtimePresenceStore } from '@/lib/agent/devices/local-runtime/presence'
import { holderChannel, parseJson } from '@/lib/agent/devices/local-runtime/protocol'
import { DeviceRuntimeSocket } from '@/lib/agent/devices/local-runtime/socket'
import {
  automaticPhone,
  pairedPhone,
  phoneImage,
  phoneSelection,
  privatePhoneSession,
} from '@/lib/agent/devices/phone'
import { getAgentDevice } from '@/lib/agent/devices/store'
import { phoneRuleDeviceId } from '@/lib/agent/phone-rule-state'
import { AppError } from '@/lib/errors'
import { zv } from '@/lib/validate'

import { agent } from './router'
import {
  assertConversationSendable,
  readTeamIdCandidate,
  resolveVerifiedTeamId,
} from './team-scope'

import type { AgentConversation } from '@/lib/agent/db'
import type { AuthVariables } from '@/middleware/auth'
import type { Context } from 'hono'

const path = '/conversations/:sessionId/phone'
const selectionSchema = z.object({ deviceId: z.string().min(1).max(128).nullable() }).strict()

async function privateSession(c: Context<{ Variables: AuthVariables }>) {
  if (c.get('agentRun') || c.get('cliToken') || c.get('previewConversationOwnerUserId'))
    throw new AppError(403, 'forbidden', 'Sign in to select a phone')
  const teamId = await resolveVerifiedTeamId(c, readTeamIdCandidate(c))
  const userId = c.get('userId')
  const sessionId = c.req.param('sessionId')

  if (!teamId || !sessionId) return null
  const conversation = await assertConversationSendable(sessionId, userId, teamId)

  return conversation && privatePhoneSession(conversation, userId) ? conversation : null
}

async function choices(conversation: AgentConversation, selected?: string) {
  const { phoneRuleId, sessionId, userId, teamId } = conversation

  if (!phoneRuleId) return phoneSelection(userId, selected)
  const pinned = teamId && (await phoneRuleDeviceId(phoneRuleId, sessionId, userId, teamId))

  return pinned ? phoneSelection(userId, selected, pinned) : { phones: [], phone: null }
}

agent.get('/phones', async (c) => {
  if (c.get('agentRun') || c.get('cliToken') || c.get('previewConversationOwnerUserId'))
    throw new AppError(403, 'forbidden', 'Sign in to select a phone')
  const teamId = await resolveVerifiedTeamId(c, readTeamIdCandidate(c))

  if (!teamId) throw new AppError(403, 'forbidden', 'Workspace membership is required')

  return c.json(await phoneSelection(c.get('userId')))
})

agent.get(path, async (c) => {
  const conversation = await privateSession(c)

  if (!conversation) return c.json({ phones: [], phone: null })
  const selection = await choices(conversation, conversation.phoneDeviceId)
  // Report the same fallback as the turn runner without pinning it or granting preview access.
  const automaticDeviceId = await automaticPhone(conversation, conversation.userId, selection.phones)

  return c.json({ ...selection, automaticDeviceId })
})

agent.patch(path, zv('json', selectionSchema), async (c) => {
  const conversation = await privateSession(c)

  if (!conversation) throw new AppError(403, 'forbidden', 'Use your own private conversation')
  const { userId, sessionId, teamId } = conversation
  const { deviceId } = c.req.valid('json')
  const selection = await choices(conversation, deviceId ?? undefined)

  if (deviceId && !selection.phones.some((phone) => phone.enabled))
    throw new AppError(409, 'phone_unavailable', 'Phone is no longer available')
  const updated = await agentConversations().updateOne(
    {
      sessionId,
      userId,
      teamId,
      ...(deviceId
        ? {
            generalAccess: 'none' as const,
            'participantIds.0': { $exists: false },
            'claudeCodePreviewContext.activeTurnKey': { $exists: false },
          }
        : {}),
    },
    deviceId
      ? { $set: { phoneDeviceId: deviceId }, $unset: { phoneDisabled: '' } }
      : { $set: { phoneDisabled: true }, $unset: { phoneDeviceId: '' } },
  )

  if (!updated.matchedCount)
    throw new AppError(
      409,
      'phone_selection_changed',
      'Enable the phone between turns in a private conversation',
    )

  const previous =
    conversation.phoneDeviceId ?? conversation.claudeCodePreviewContext?.activePhoneId

  if (!deviceId && previous) {
    await tunnelBus().publish(
      holderChannel(userId, previous),
      JSON.stringify({ t: 'revoke-actor', actorId: userId, teamId, phoneSession: sessionId }),
    )
  }

  return c.json(selection)
})

// Preview never enters the model context, stored messages or the action stream.
agent.post(`${path}/preview`, zv('json', selectionSchema), async (c) => {
  const conversation = await privateSession(c)
  const { deviceId } = c.req.valid('json')

  if (!conversation?.teamId || !deviceId || conversation.phoneDeviceId !== deviceId)
    throw new AppError(403, 'forbidden', 'Select the phone in your own private conversation')
  const { userId, teamId, sessionId } = conversation

  if (!pairedPhone(await getAgentDevice(userId, deviceId), userId))
    throw new AppError(409, 'phone_unavailable', 'Phone is no longer available')
  const socket = new DeviceRuntimeSocket(
    { userId, actorId: userId, teamId, deviceId, phoneSession: sessionId, purpose: 'phonePreview' },
    { bus: tunnelBus(), presence: runtimePresenceStore() },
  )
  const frame = await new Promise<unknown>((resolve) => {
    const timer = setTimeout(() => {
      socket.close()
    }, 6000)

    socket.addEventListener('close', () => {
      clearTimeout(timer)
      resolve(null)
    })
    socket.addEventListener('message', ({ data }) => {
      resolve(parseJson(String(data)))
      socket.close()
    })
    void socket.connect()
  })
  const image = phoneImage.safeParse(frame)

  if (!image.success) throw new AppError(409, 'preview_unavailable', 'Virtual display unavailable')
  c.header('Cache-Control', 'no-store')

  return c.json(image.data)
})
