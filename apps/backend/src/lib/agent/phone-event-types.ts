import { z } from 'zod'

const eventId = z.string().min(1).max(128).regex(/^[a-zA-Z0-9_-]+$/u)
const packageName = z.string().trim().min(1).max(255).regex(/^[a-zA-Z]\w*(?:\.[a-zA-Z]\w*)+$/u)

const notification = z.object({ type: z.literal('notification'), packageName }).strict()
const charging = z.object({ type: z.literal('charging'), charging: z.boolean() }).strict()
const wifi = z
  .object({ type: z.literal('wifi'), connected: z.boolean(), ssid: z.string().min(1).max(32).optional() })
  .strict()
const bluetooth = z
  .object({
    type: z.literal('bluetooth'),
    connected: z.boolean(),
    deviceName: z.string().min(1).max(248).optional(),
  })
  .strict()
const headset = z.object({ type: z.literal('headset'), plugged: z.boolean() }).strict()
const battery = z
  .object({
    type: z.literal('battery'),
    percent: z.number().int().min(1).max(99),
    direction: z.enum(['below', 'above']),
  })
  .strict()
const display = z.object({ type: z.literal('display'), state: z.enum(['on', 'off', 'unlock']) }).strict()
const appOpen = z.object({ type: z.literal('app_open'), packageName }).strict()
const geofence = z
  .object({
    type: z.literal('geofence'),
    latitude: z.number().min(-90).max(90),
    longitude: z.number().min(-180).max(180),
    radiusMeters: z.number().min(50).max(100_000),
    entering: z.boolean(),
  })
  .strict()
const geofenceEvent = z
  .object({
    type: z.literal('geofence'),
    ruleId: z.string().regex(/^[0-9a-f]{24}$/u),
    revision: z.number().int().positive(),
    entering: z.boolean(),
  })
  .strict()

export const phoneEventConditions = [
  notification.extend({ cooldownSeconds: z.number().int().min(1).max(86400).default(60) }),
  charging,
  wifi,
  bluetooth,
  headset,
  battery,
  display,
  appOpen,
  geofence,
] as const
export type PhoneEventCondition = z.output<(typeof phoneEventConditions)[number]>

export const phoneEvent = z.discriminatedUnion('type', [
  notification.extend({ id: eventId }),
  charging.extend({ id: eventId }),
  wifi.extend({ id: eventId }),
  bluetooth.extend({ id: eventId }),
  headset.extend({ id: eventId }),
  battery.extend({ id: eventId }),
  display.extend({ id: eventId }),
  appOpen.extend({ id: eventId }),
  geofenceEvent.extend({ id: eventId }),
])
export type PhoneEvent = z.infer<typeof phoneEvent>

export type PhoneEventSubscription =
  | Exclude<PhoneEventCondition, { type: 'charging' | 'notification' | 'geofence' }>
  | (z.output<typeof geofence> & Pick<z.output<typeof geofenceEvent>, 'ruleId' | 'revision'>)

export type PhoneSubscriptions = {
  notificationPackages: string[]
  charging: boolean[]
  events?: PhoneEventSubscription[]
}
