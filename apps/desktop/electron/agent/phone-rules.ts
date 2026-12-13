import { callJson, teamQuery } from './http'

import type {
  CreatePhoneRuleInput,
  PhoneRule,
  PhoneRuleList,
  UpdatePhoneRuleInput,
} from '../../src/api/phone-rule-types'

const phoneRulesPath = '/agent/phone-rules'

function phoneRulePath(teamId: string, ruleId: string) {
  return `${phoneRulesPath}/${encodeURIComponent(ruleId)}${teamQuery(teamId)}`
}

export function listPhoneRules(teamId: string): Promise<PhoneRuleList> {
  return callJson('GET', `${phoneRulesPath}${teamQuery(teamId)}`)
}

export function createPhoneRule(teamId: string, input: CreatePhoneRuleInput): Promise<PhoneRule> {
  return callJson('POST', `${phoneRulesPath}${teamQuery(teamId)}`, input)
}

export function updatePhoneRule(
  teamId: string,
  ruleId: string,
  input: UpdatePhoneRuleInput,
): Promise<PhoneRule> {
  return callJson('PATCH', phoneRulePath(teamId, ruleId), input)
}

export function deletePhoneRule(teamId: string, ruleId: string): Promise<{ ok: true }> {
  return callJson('DELETE', phoneRulePath(teamId, ruleId))
}
