import { z } from 'zod'

import {
  DEVICE_JOIN_TOKEN_DEFAULT_TTL_SEC,
  DEVICE_JOIN_TOKEN_MAX_TTL_SEC,
} from '@/lib/agent/devices/join-tokens'

export const deviceRegistrationSchema = z.object({
  deviceId: z.string().trim().min(1).max(128),
  label: z.string().trim().min(1).max(200),
  platform: z.string().trim().min(1).max(64),
  model: z.string().trim().min(1).max(64).optional(),
  allowLocalExec: z.boolean(),
})

export const joinTokenSchema = z.object({
  kind: z.literal('phone').optional(),
  label: z.string().trim().min(1).max(200).optional(),
  expiresInSec: z
    .number()
    .int()
    .min(60)
    .max(DEVICE_JOIN_TOKEN_MAX_TTL_SEC)
    .default(DEVICE_JOIN_TOKEN_DEFAULT_TTL_SEC),
})
