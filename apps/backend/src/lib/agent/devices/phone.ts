import { z } from 'zod'

import { runtimePresenceStore } from './local-runtime/presence'
import { listAgentDevicesForUser } from './store'

import type { AgentDevice } from './store'
import type { AgentConversation } from '@/lib/agent/db'

export function privatePhoneSession(conversation: AgentConversation, userId: string) {
  return (
    conversation.userId === userId &&
    conversation.generalAccess === 'none' &&
    !conversation.participantIds?.length &&
    !conversation.kind &&
    !conversation.public &&
    !conversation.external &&
    !conversation.archivedAt
  )
}

// Phone selection can change after the runtime has already read its system prompt.
export function withPhoneContext(
  context: string | undefined,
  conversation: AgentConversation | null | undefined,
  actorId: string,
  fallbackPhoneId?: string,
) {
  const deviceId = conversation?.phoneDeviceId ?? fallbackPhoneId

  if (!deviceId || !conversation || !privatePhoneSession(conversation, actorId)) return context
  const note =
    'An Android phone is available for this turn. For requests about that phone, use nuphos-tools.local_phone and omit device. Use tool="battery" for charge level and charging state. Do not use ADB, shell commands or credential discovery to access it.'

  return context ? `${context}\n\n${note}` : note
}

export async function automaticPhone(
  session: AgentConversation | null | undefined,
  userId: string,
  available?: { deviceId: string; state: string }[],
): Promise<string | undefined> {
  if (
    !session ||
    session.phoneDeviceId ||
    session.phoneDisabled ||
    session.phoneRuleId ||
    !privatePhoneSession(session, userId)
  )
    return
  const phones = available ?? (await phoneSelection(userId).catch(() => ({ phones: [] }))).phones
  const online = phones.filter((phone) => phone.state === 'online')

  return online.length === 1 ? online[0]?.deviceId : undefined
}

export function pairedPhone(device: AgentDevice | null, userId: string) {
  return (
    device?.kind === 'phone' &&
    device.userId === userId &&
    !device.allowLocalExec &&
    Boolean(device.credentialHash)
  )
}

export async function phoneSelection(userId: string, selected?: string, pinned?: string) {
  const paired = (await listAgentDevicesForUser(userId)).filter(
    (device) => pairedPhone(device, userId) && (!pinned || device.deviceId === pinned),
  )
  const phones = await Promise.all(
    paired.map(async ({ deviceId, label }) => {
      const presence = await runtimePresenceStore().get(userId, deviceId)
      const state = presence?.status?.localPhone
        ? (presence.status.phoneState ?? 'online')
        : 'offline'

      return {
        deviceId,
        label,
        state,
        enabled: deviceId === selected,
        virtualPreview: presence?.status?.virtualPreview === true,
      }
    }),
  )
  const chosen = phones.find((phone) => phone.enabled)

  return { phones, phone: chosen ?? (phones.length === 1 ? phones[0] : null) }
}

// Android identifies its running local service. Never substitute another phone.
export async function initialPhoneForChat(userId: string, client: string, localId?: string) {
  if (client === 'android') {
    if (typeof localId !== 'string' || !localId || localId.length > 128) return
  } else if (client !== 'desktop' && client !== 'ios') return

  const { phone } = await phoneSelection(
    userId,
    undefined,
    client === 'android' ? localId : undefined,
  )

  return phone?.state === 'online' ? phone.deviceId : undefined
}

export const phoneImage = z.object({
  imageBase64: z.string().min(1),
  mimeType: z.literal('image/jpeg'),
  width: z.number().int().positive(),
  height: z.number().int().positive(),
})
