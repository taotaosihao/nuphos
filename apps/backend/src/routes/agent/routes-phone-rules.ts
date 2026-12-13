import { z } from 'zod'

import {
  createPhoneRule,
  deletePhoneRule,
  listPhoneRules,
  updatePhoneRule,
} from '@/lib/agent/phone-rules'
import { CRON_TIME_ZONE, isValidCronExpression, isValidTimeZone } from '@/lib/cron'
import { AppError } from '@/lib/errors'
import { zv } from '@/lib/validate'

import { agent } from './router'
import { readTeamIdCandidate, resolveVerifiedTeamId } from './team-scope'

import type { AuthVariables } from '@/middleware/auth'
import type { Context } from 'hono'

const condition = z.discriminatedUnion('type', [
  z
    .object({
      type: z.literal('cron'),
      expression: z.string().trim().min(1).max(100).refine(isValidCronExpression),
      timeZone: z.string().trim().max(100).refine(isValidTimeZone).default(CRON_TIME_ZONE),
    })
    .strict(),
  z
    .object({
      type: z.literal('notification'),
      packageName: z
        .string()
        .trim()
        .min(1)
        .max(255)
        .regex(/^[a-zA-Z]\w*(?:\.[a-zA-Z]\w*)+$/u),
      cooldownSeconds: z.number().int().min(1).max(86400).default(60),
    })
    .strict(),
  z.object({ type: z.literal('charging'), charging: z.boolean() }).strict(),
])
const createPhoneRuleInput = z
  .object({
    deviceId: z.string().min(1).max(128),
    name: z.string().trim().min(1).max(100),
    instructions: z.string().trim().min(1).max(3000),
    condition,
    enabled: z.boolean().optional(),
  })
  .strict()
const updatePhoneRuleInput = createPhoneRuleInput.omit({ deviceId: true }).partial()

async function phoneRuleScope(c: Context<{ Variables: AuthVariables }>) {
  if (c.get('agentRun') || c.get('cliToken') || c.get('previewConversationOwnerUserId'))
    throw new AppError(403, 'forbidden', 'Sign in to manage phone rules')
  const teamId = await resolveVerifiedTeamId(c, readTeamIdCandidate(c))

  if (!teamId) throw new AppError(403, 'forbidden', 'Workspace membership is required')

  return { userId: c.get('userId'), teamId }
}

agent.get('/phone-rules', async (c) =>
  c.json({ rules: await listPhoneRules(await phoneRuleScope(c)) }),
)
agent.post('/phone-rules', zv('json', createPhoneRuleInput), async (c) =>
  c.json(await createPhoneRule(await phoneRuleScope(c), c.req.valid('json')), 201),
)
agent.patch('/phone-rules/:ruleId', zv('json', updatePhoneRuleInput), async (c) =>
  c.json(
    await updatePhoneRule(await phoneRuleScope(c), c.req.param('ruleId'), c.req.valid('json')),
  ),
)
agent.delete('/phone-rules/:ruleId', async (c) => {
  await deletePhoneRule(await phoneRuleScope(c), c.req.param('ruleId'))

  return c.json({ ok: true })
})
