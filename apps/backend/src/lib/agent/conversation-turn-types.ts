import type { ConversationTriggerRun } from './conversation-trigger-run'
import type { AgentConversation } from './db'
import type { MessageMetadata } from './message-metadata'
import type { PendingUserMessage } from './pending-messages'

export type ConversationTurn = {
  userId: string
  teamId: string
  targetSessionId: string
  messageId: string
  locale: string
  /** The Trigger fire this turn answers, when it came from one. */
  trigger?: ConversationTriggerRun
  // `answers`: the question this message answers, when it carries a person's answer to one.
} & Pick<PendingUserMessage, 'answers' | 'speaksIn' | 'phoneRule'>

export type TurnArgs = [
  data: ConversationTurn,
  target: AgentConversation,
  renderedText: string,
  source: 'agent.thread' | 'agent.resource',
  metadata: MessageMetadata,
]
