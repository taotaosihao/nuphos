import { assertNotChannel } from '@/lib/agent/db/channels'
import { initialPhoneForChat } from '@/lib/agent/devices/phone'
import { fallBackBeforeTurn } from '@/lib/claude-code-preview/runtime-fallback'
import { requestClient } from '@/lib/request-origin'

import { isFirstTurn } from './chat-permission-mode'
import { assertConversationSendable, resolveReadableConversationForResume } from './team-scope'

import type { AgentChatBody } from './types'
import type { AgentConversation } from '@/lib/agent/db'
import type { AuthVariables } from '@/middleware/auth'
import type { Context } from 'hono'

/**
 * The conversation a chat post is for: the one to resume, or the one sent to,
 * moved down its owner's fallback list when its agent is unreachable. A channel
 * has no agent, so it is refused here, before any of the post is written.
 */
export async function resolveChatConversation(
  body: Pick<AgentChatBody, 'id' | 'resume'>,
  userId: string,
  teamId: Parameters<typeof assertConversationSendable>[2],
) {
  const conversation = body.resume
    ? await resolveReadableConversationForResume(body.id, userId, teamId)
    : await fallBackBeforeTurn(await assertConversationSendable(body.id, userId, teamId), userId)

  assertNotChannel(conversation)

  return conversation
}

export async function initialChatPhone(
  c: Context<{ Variables: AuthVariables }>,
  body: AgentChatBody,
  existing: AgentConversation | null,
) {
  if (
    existing ||
    !isFirstTurn(body, null) ||
    body.continueAfterInterruption ||
    body.resumeReason ||
    c.get('agentRun') ||
    c.get('cliToken') ||
    c.get('previewConversationOwnerUserId')
  )
    return

  const client = requestClient((name) => c.req.header(name))

  // Missing presence must not prevent a normal chat from starting.
  return initialPhoneForChat(c.get('userId'), client, body.initialPhoneDeviceId).catch(
    () => undefined,
  )
}
