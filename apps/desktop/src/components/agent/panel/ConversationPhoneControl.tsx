import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Smartphone } from 'lucide-react'
import { useContext } from 'react'

import { api } from '../../../api'
import { WorkspaceTabContext } from '../../../hooks/useWorkspaceTab'
import { t } from '../../../i18n'
import { Button } from '../../ui/button'
import { AppSelect } from '../../ui/select'
import { Switch } from '../../ui/Switch'
import { toast } from '../../ui/toast'

import { PhonePreviewControl } from './PhonePreviewControl'

export function ConversationPhoneControl({
  sessionId,
  teamId,
}: {
  sessionId: string
  teamId: string
}) {
  const client = useQueryClient()
  const activeTab = useContext(WorkspaceTabContext)?.isActive ?? true
  const queryKey = ['conversation-phone', teamId, sessionId]
  const query = useQuery({
    queryKey,
    queryFn: () => api.agentConversationPhone(sessionId, teamId),
    retry: false,
    refetchInterval: (q) => (q.state.data?.phones.length ? 5000 : false),
  })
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

  if (!phones.length) return null
  const state = {
    online: t('Online'),
    busy: t('Busy'),
    offline: t('Offline'),
    locked: t('Phone locked'),
    accessibility_off: t('Accessibility service off'),
  }
  const selected = phone?.enabled ? phone : null
  const canPreview =
    selected?.virtualPreview &&
    (selected.state === 'online' || selected.state === 'busy') &&
    activeTab &&
    !save.isPending &&
    !query.isError

  return (
    <div
      title={t('Allow phone control in this conversation')}
      className="mx-1 mb-1 flex min-w-0 items-center gap-2 rounded-lg bg-surface px-2.5 py-2 text-xs"
    >
      <Smartphone className="h-4 w-4 shrink-0 text-secondary" />
      {phones.length > 1 ? (
        <AppSelect
          size="sm"
          className="min-w-0 flex-1"
          value={selected?.deviceId ?? ''}
          placeholder={t('Choose a phone to control')}
          ariaLabel={t('Choose a phone to control')}
          disabled={save.isPending || query.isError}
          options={phones.map((item) => ({
            value: item.deviceId,
            label: `${item.label} · ${item.deviceId.slice(-8)}`,
            description: state[item.state],
            disabled: item.state !== 'online',
          }))}
          onValueChange={(id) => {
            if (id && id !== selected?.deviceId) save.mutate(id)
          }}
        />
      ) : (
        <span className="min-w-0 flex-1 truncate font-medium text-main">{phones[0]?.label}</span>
      )}
      {(phone ?? query.isError) && (
        <span className="text-secondary">
          {query.isError || !phone ? t('Unavailable') : state[phone.state]}
        </span>
      )}
      {canPreview && (
        <PhonePreviewControl
          key={`${teamId}:${sessionId}:${selected.deviceId}`}
          phone={selected}
          sessionId={sessionId}
          teamId={teamId}
        />
      )}
      {selected ? (
        <Button
          size="xs"
          variant="secondary"
          disabled={save.isPending}
          onClick={() => save.mutate(null)}
        >
          {t('Stop')}
        </Button>
      ) : (
        phones.length === 1 &&
        phone && (
          <Switch
            checked={false}
            label={t('Allow phone control in this conversation')}
            disabled={save.isPending || query.isError || phone.state !== 'online'}
            onChange={() => save.mutate(phone.deviceId)}
          />
        )
      )}
    </div>
  )
}
