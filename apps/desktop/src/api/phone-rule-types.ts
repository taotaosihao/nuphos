export type PhoneRuleCondition =
  | { type: 'cron'; expression: string; timeZone?: string }
  | { type: 'notification'; packageName: string; cooldownSeconds?: number }
  | { type: 'charging'; charging: boolean }
  | { type: 'wifi'; connected: boolean; ssid?: string }
  | { type: 'bluetooth'; connected: boolean; deviceName?: string }
  | { type: 'headset'; plugged: boolean }
  | { type: 'battery'; percent: number; direction: 'below' | 'above' }
  | { type: 'display'; state: 'on' | 'off' | 'unlock' }
  | { type: 'app_open'; packageName: string }
  | {
      type: 'geofence'
      latitude: number
      longitude: number
      radiusMeters: number
      entering: boolean
    }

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
