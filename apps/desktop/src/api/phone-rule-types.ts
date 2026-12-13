export type PhoneRuleCondition =
  | { type: 'cron'; expression: string; timeZone?: string }
  | { type: 'notification'; packageName: string; cooldownSeconds?: number }
  | { type: 'charging'; charging: boolean }

export type CreatePhoneRuleInput = {
  deviceId: string
  name: string
  instructions: string
  condition: PhoneRuleCondition
  enabled?: boolean
}

export type UpdatePhoneRuleInput = Partial<Omit<CreatePhoneRuleInput, 'deviceId'>>

export type PhoneRule = Required<CreatePhoneRuleInput> & {
  id: string
  sessionId: string
  createdAt: string
  updatedAt: string
}

export type PhoneRuleList = { rules: PhoneRule[] }
