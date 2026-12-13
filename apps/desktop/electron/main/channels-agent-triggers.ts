import * as agent from '../agent'

export const agentTriggerChannels = {
  'agent:listPhoneRules': (_e: unknown, teamId: string) => agent.listPhoneRules(teamId),
  'agent:createPhoneRule': (_e: unknown, ...args: Parameters<typeof agent.createPhoneRule>) =>
    agent.createPhoneRule(...args),
  'agent:updatePhoneRule': (_e: unknown, ...args: Parameters<typeof agent.updatePhoneRule>) =>
    agent.updatePhoneRule(...args),
  'agent:deletePhoneRule': (_e: unknown, teamId: string, ruleId: string) =>
    agent.deletePhoneRule(teamId, ruleId),
  'agent:listTriggers': (_e: unknown, teamId?: string, targetSessionId?: string) =>
    agent.listAgentTriggers(teamId, targetSessionId),
  'agent:getTrigger': (_e: unknown, triggerId: string, teamId?: string) =>
    agent.getAgentTrigger(triggerId, teamId),
  'agent:updateTrigger': (
    _e: unknown,
    triggerId: string,
    patch: agent.UpdateAgentTriggerInput,
    teamId?: string,
  ) => agent.updateAgentTrigger(triggerId, patch, teamId),
  'agent:deleteTrigger': (_e: unknown, triggerId: string, teamId?: string) =>
    agent.deleteAgentTrigger(triggerId, teamId),
} as const
