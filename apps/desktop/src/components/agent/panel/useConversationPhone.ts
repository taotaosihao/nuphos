import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useContext } from 'react'

import { api } from '../../../api'
import { WorkspaceTabContext } from '../../../hooks/useWorkspaceTab'
import { t } from '../../../i18n'
import { conversationPhoneQuery } from '../../../lib/query/team'
import { toast } from '../../ui/toast'

export type PhoneScope = { sessionId: string; teamId: string }

export function useConversationPhone({ sessionId, teamId }: PhoneScope) {
  const client = useQueryClient()
  const activeTab = useContext(WorkspaceTabContext)?.isActive ?? true
  const options = conversationPhoneQuery(teamId, sessionId)
  const { queryKey } = options
  const query = useQuery({ ...options, enabled: activeTab })
  const save = useMutation({
    mutationFn: (deviceId: string | null) =>
      api.agentConversationPhone(sessionId, teamId, deviceId),
    onMutate: () => client.cancelQueries({ queryKey }),
    onSuccess: (result) => {
      client.setQueryData(queryKey, result)
    },
    onError: (error) => toast.apiError(t('Could not update the device'), error),
  })
  const phone = query.data?.phone
  const phones = query.data?.phones ?? []

  const state = {
    online: t('Online'),
    busy: t('Busy'),
    offline: t('Offline'),
    locked: t('Phone locked'),
    accessibility_off: t('Accessibility service off'),
  }
  const selected = phone?.enabled ? phone : null
  const automatic = selected
    ? undefined
    : phones.find((item) => item.deviceId === query.data?.automaticDeviceId)
  const current = automatic ?? phone

  return { query, save, phones, state, selected, automatic, current, activeTab }
}
