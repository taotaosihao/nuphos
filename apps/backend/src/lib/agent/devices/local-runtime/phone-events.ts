import { logEvent } from '@/lib/observability'

import type { TunnelHolderDeps } from './holder-types'
import type { LocalRuntimeStatus } from './protocol'
import type { PhoneEvent, PhoneSubscriptions } from '../../phone-event-types'

export function phoneEvents(
  userId: string,
  deviceId: string,
  deps: TunnelHolderDeps,
  publish: (rules: PhoneSubscriptions | null) => void,
) {
  let revision = 0

  return {
    status: ({ phoneState, virtualPreview }: LocalRuntimeStatus): LocalRuntimeStatus => ({
      localPhone: true,
      agents: {},
      phoneState,
      virtualPreview,
    }),
    async refresh() {
      if (deps.kind !== 'phone' || !deps.phoneEventSubscriptions) return
      // A slower initial query must never restore subscriptions removed by a later edit.
      const request = ++revision
      const rules = await deps.phoneEventSubscriptions(userId, deviceId).catch(() => null)

      if (request === revision) publish(rules)
    },
    receive(event: PhoneEvent) {
      if (deps.kind !== 'phone') return
      void deps.dispatchPhoneEvent?.(userId, deviceId, event).catch(() => {
        logEvent('warn', 'agent.phone.event_failed', { user_id: userId, device_id: deviceId })
      })
    },
  }
}
