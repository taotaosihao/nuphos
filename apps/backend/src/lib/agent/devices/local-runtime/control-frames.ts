import { z } from 'zod'

const eventId = z
  .string()
  .min(1)
  .max(128)
  .regex(/^[a-zA-Z0-9_-]+$/u)

export const phoneEvent = z.discriminatedUnion('type', [
  z.object({ id: eventId, type: z.literal('charging'), charging: z.boolean() }).strict(),
  z
    .object({
      id: eventId,
      type: z.literal('notification'),
      packageName: z.string().min(1).max(255),
    })
    .strict(),
])
export type PhoneEvent = z.infer<typeof phoneEvent>
export type PhoneSubscriptions = { notificationPackages: string[]; charging: boolean[] }

export const phoneStatus = {
  localPhone: z.boolean().optional(),
  virtualPreview: z.boolean().optional(),
  phoneState: z.enum(['online', 'busy', 'locked', 'accessibility_off']).optional(),
}

// Why the computer gave up its previous tunnel, sent once the new one is open.
export const droppedFrame = z.object({
  t: z.literal('dropped'),
  reason: z.enum(['idle', 'error', 'closed', 'reconnect']),
  code: z.number().int().optional(),
  silentMs: z.number().int().nonnegative(),
})
