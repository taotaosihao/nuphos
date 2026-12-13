import { Smartphone } from 'lucide-react'

import { t } from '../../../i18n'
import { Button } from '../../ui/button'
import { AppSelect } from '../../ui/select'
import { Switch } from '../../ui/Switch'

import { PhonePreviewControl } from './PhonePreviewControl'
import { useConversationPhone } from './useConversationPhone'

import type { PhoneScope } from './useConversationPhone'

export function ConversationPhoneControl({ sessionId, teamId }: PhoneScope) {
  const { query, save, phones, state, selected, automatic, current, activeTab } =
    useConversationPhone({ sessionId, teamId })

  if (!phones.length) return null
  const canPreview =
    selected?.virtualPreview &&
    (selected.state === 'online' || selected.state === 'busy') &&
    activeTab &&
    !save.isPending &&
    !query.isError

  return (
    <div
      title={t('Allow phone control in this conversation')}
      className="mx-1 mb-1 flex min-w-0 flex-wrap items-center gap-1.5 border-b border-line-control pb-1.5 text-xs"
    >
      <Smartphone className="h-4 w-4 shrink-0 text-secondary" />
      {phones.length > 1 ? (
        <AppSelect
          size="sm"
          className="min-w-0 flex-1 basis-32"
          value={current?.deviceId ?? ''}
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
      {automatic && !query.isError && (
        <span className="rounded bg-state-selected px-1.5 py-0.5 text-tertiary">{t('Auto')}</span>
      )}
      {(current ?? query.isError) && (
        <span className="text-secondary">
          {query.isError || !current ? t('Unavailable') : state[current.state]}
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
      {automatic && !query.isError && (
        <Button
          size="xs"
          variant="secondary"
          disabled={save.isPending}
          onClick={() => save.mutate(automatic.deviceId)}
        >
          {t('Pin phone')}
        </Button>
      )}
      {selected || automatic ? (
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
        current && (
          <Switch
            checked={false}
            label={t('Allow phone control in this conversation')}
            disabled={save.isPending || query.isError || current.state !== 'online'}
            onChange={() => save.mutate(current.deviceId)}
          />
        )
      )}
    </div>
  )
}
