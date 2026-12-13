import { z } from 'zod'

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
