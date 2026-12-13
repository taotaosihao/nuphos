import { callJson, teamQuery } from './http'

import type { GeneralAccess } from '../../src/api/agent-types'
import type {
  ConversationAccessState,
  ConversationPhoneSelection,
  PhonePreviewFrame,
} from '../../src/api/window-session-access'

type ParticipantsResponse = ConversationAccessState

export function conversationPhone(
  sessionId: string,
  teamId: string,
  deviceId?: string | null,
): Promise<ConversationPhoneSelection> {
  const path = `/agent/conversations/${encodeURIComponent(sessionId)}/phone${teamQuery(teamId)}`

  return deviceId === undefined
    ? callJson('GET', path, undefined, 12000)
    : callJson('PATCH', path, { deviceId }, 12000)
}

export function conversationPhonePreview(
  sessionId: string,
  teamId: string,
  deviceId: string,
): Promise<PhonePreviewFrame> {
  const path = `/agent/conversations/${encodeURIComponent(sessionId)}/phone/preview${teamQuery(teamId)}`

  return callJson('POST', path, { deviceId }, 8_000)
}

function participantsPath(sessionId: string, teamId?: string): string {
  return `/agent/conversations/${encodeURIComponent(sessionId)}/participants${teamQuery(teamId)}`
}

export function getConversationParticipants(
  sessionId: string,
  teamId?: string,
): Promise<ParticipantsResponse> {
  return callJson('GET', participantsPath(sessionId, teamId), undefined, 12_000)
}

/**
 * Someone who cannot use the session's computer is refused with
 * `computer_use_required` until the invite confirms giving them `use` of it,
 * so the error keeps its code for the renderer's confirmation. The answer is
 * always sent: a request without one comes from an older release, whose
 * invitees join reading only.
 */
export function inviteConversationParticipants(
  sessionId: string,
  teamId: string,
  userIds: string[],
  grantComputerUse: boolean,
): Promise<ParticipantsResponse> {
  return callJson(
    'POST',
    participantsPath(sessionId, teamId),
    { userIds, grantComputerUse },
    12_000,
  )
}

export function setConversationGeneralAccess(
  sessionId: string,
  teamId: string,
  generalAccess: GeneralAccess,
): Promise<ParticipantsResponse> {
  const path = `/agent/conversations/${encodeURIComponent(sessionId)}/access${teamQuery(teamId)}`

  return callJson('PATCH', path, { generalAccess }, 12_000)
}

export function removeConversationParticipant(
  sessionId: string,
  teamId: string,
  userId: string,
): Promise<ParticipantsResponse> {
  const path = `/agent/conversations/${encodeURIComponent(sessionId)}/participants/${encodeURIComponent(userId)}${teamQuery(teamId)}`

  return callJson('DELETE', path, undefined, 12_000)
}
