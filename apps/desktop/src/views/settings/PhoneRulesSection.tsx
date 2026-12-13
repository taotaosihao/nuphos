import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useId, useState } from 'react'

import { api, decideErrorToast } from '../../api'
import { ChatLink } from '../../components/agent/MessageResponse'
import { triggerSchedule } from '../../components/agent/panel/triggerSchedule'
import { ConfirmDialog } from '../../components/ConfirmDialog'
import { Button } from '../../components/ui/button'
import { Switch } from '../../components/ui/Switch'
import { t } from '../../i18n'
import { queryKeys } from '../../lib/query/keys'
import { viewerTimeZone } from '../triggers/cronTime'

import { PhoneRuleEditor } from './PhoneRuleEditor'
import { PanelHeading } from './RuntimePanel'
import { LoadFailed } from './shared'

import type { AgentDevice } from '../../api'
import type {
  CreatePhoneRuleInput,
  PhoneRule,
  PhoneRuleCondition,
} from '../../api/phone-rule-types'

function describeCondition(condition: PhoneRuleCondition): string {
  switch (condition.type) {
    case 'cron':
      return triggerSchedule(
        { triggerType: 'cron', cronExpression: condition.expression, timeZone: condition.timeZone },
        viewerTimeZone(),
      )
    case 'notification':
      return t('Notification from {app} · {seconds}s cooldown', {
        app: condition.packageName,
        seconds: condition.cooldownSeconds ?? 60,
      })
    case 'charging':
      return condition.charging ? t('When charging starts') : t('When charging stops')
    case 'wifi': {
      const state = condition.connected ? t('Wi-Fi connects') : t('Wi-Fi disconnects')

      return condition.ssid ? `${state} · ${condition.ssid}` : state
    }
    case 'bluetooth': {
      const state = condition.connected ? t('Bluetooth device connects') : t('Bluetooth device disconnects')

      return condition.deviceName ? `${state} · ${condition.deviceName}` : state
    }
    case 'headset':
      return condition.plugged ? t('Headset plugged in') : t('Headset unplugged')
    case 'battery':
      return condition.direction === 'below'
        ? t('Battery falls to {percent}%', { percent: condition.percent })
        : t('Battery rises to {percent}%', { percent: condition.percent })
    case 'display':
      if (condition.state === 'on') return t('Screen turns on')
      if (condition.state === 'off') return t('Screen turns off')

      return t('Phone unlocks')
    case 'app_open':
      return t('{app} opens', { app: condition.packageName })
    case 'geofence': {
      const state = condition.entering ? t('Enters the area') : t('Leaves the area')
      const radius = t('{meters} m radius', { meters: condition.radiusMeters })

      return `${state} · ${String(condition.latitude)}, ${String(condition.longitude)} · ${radius}`
    }
  }
}

function PhoneRuleRow({
  rule,
  phone,
  teamId,
  busy,
  onToggle,
  onEdit,
  onDelete,
}: {
  rule: PhoneRule
  phone?: AgentDevice
  teamId: string
  busy: boolean
  onToggle: (enabled: boolean) => void
  onEdit: () => void
  onDelete: () => void
}) {
  const phoneLabel = phone
    ? `${phone.label} · ${phone.deviceId.slice(-8)}`
    : t('Phone no longer paired')

  return (
    <li className="flex flex-wrap items-center gap-x-4 gap-y-2 py-3 text-[13px]">
      <div className="min-w-0 flex-1 basis-48 break-words">
        <div className="font-medium text-main">{rule.name}</div>
        <div className="mt-0.5 text-xs text-secondary">
          {phoneLabel} · {describeCondition(rule.condition)}
        </div>
      </div>
      <div className="flex flex-wrap items-center gap-2">
        <ChatLink
          link={`/teams/${encodeURIComponent(teamId)}/agent/${encodeURIComponent(rule.sessionId)}`}
        >
          {t('Open Task')}
        </ChatLink>
        <Button size="sm" variant="ghost" disabled={busy} onClick={onEdit}>
          {t('Edit')}
        </Button>
        <Button size="sm" variant="ghost" disabled={busy} onClick={onDelete}>
          {t('Delete')}
        </Button>
        <Switch
          label={t('Enable rule {name}', { name: rule.name })}
          checked={rule.enabled}
          disabled={busy || (!phone && !rule.enabled)}
          onChange={onToggle}
        />
      </div>
    </li>
  )
}

export function PhoneRulesSection({
  teamId,
  phones,
  active,
}: {
  teamId: string
  phones: AgentDevice[]
  active: boolean
}) {
  const headingId = useId()
  const client = useQueryClient()
  const queryKey = ['phone-rules', teamId]
  const list = useQuery({
    queryKey,
    queryFn: () => api.agentListPhoneRules(teamId),
    enabled: active,
    retry: false,
  })
  const [editor, setEditor] = useState<PhoneRule | 'new' | null>(null)
  const [deleting, setDeleting] = useState<PhoneRule | null>(null)
  const refresh = () => client.invalidateQueries({ queryKey })
  const toggle = useMutation({
    mutationFn: ({ id, enabled }: { id: string; enabled: boolean }) =>
      api.agentUpdatePhoneRule(teamId, id, { enabled }),
    onSettled: refresh,
  })

  async function save(input: CreatePhoneRuleInput) {
    if (!editor) return
    if (editor === 'new') {
      await api.agentCreatePhoneRule(teamId, input)
      void client.invalidateQueries({ queryKey: queryKeys.agentSessions(teamId) })
    } else {
      const { name, instructions, condition } = input

      await api.agentUpdatePhoneRule(teamId, editor.id, { name, instructions, condition })
    }
    await refresh()
    setEditor(null)
  }

  const rules = list.data?.rules ?? []
  const toggleError = toggle.isError ? decideErrorToast(toggle.error) : null

  if (!phones.length && !rules.length) return null

  return (
    <section aria-labelledby={headingId} className="mb-4 min-w-0">
      <PanelHeading
        id={headingId}
        title={t('Phone rules')}
        right={
          <Button
            size="sm"
            variant="secondary"
            disabled={phones.length === 0 || !list.data || toggle.isPending}
            onClick={() => {
              toggle.reset()
              setEditor('new')
            }}
          >
            {t('Add rule')}
          </Button>
        }
      />
      {list.isPending && <div aria-busy="true" className="h-12 rounded-lg bg-state-selected" />}
      {list.isError && (
        <LoadFailed
          message={t('Could not load phone rules.')}
          onRetry={() => void list.refetch()}
        />
      )}
      {toggleError && (
        <p role="alert" className="mb-2 text-xs text-error">
          {toggleError.action === 'show'
            ? toggleError.description
            : t('Could not update the rule.')}
        </p>
      )}
      {list.isSuccess && rules.length === 0 && (
        <p className="text-[13px] text-tertiary">{t('No phone rules yet.')}</p>
      )}
      <ul className="divide-y divide-line-control">
        {rules.map((rule) => (
          <PhoneRuleRow
            key={rule.id}
            rule={rule}
            phone={phones.find((phone) => phone.deviceId === rule.deviceId)}
            teamId={teamId}
            busy={toggle.isPending}
            onToggle={(enabled) => toggle.mutate({ id: rule.id, enabled })}
            onEdit={() => {
              toggle.reset()
              setEditor(rule)
            }}
            onDelete={() => {
              toggle.reset()
              setDeleting(rule)
            }}
          />
        ))}
      </ul>
      {editor && active && (
        <PhoneRuleEditor
          key={editor === 'new' ? editor : editor.id}
          rule={editor === 'new' ? undefined : editor}
          phones={phones}
          onClose={() => setEditor(null)}
          onSave={save}
        />
      )}
      <ConfirmDialog
        open={deleting !== null && active}
        title={t('Delete phone rule')}
        description={t('Delete “{name}”? The rule will stop triggering its Task.', {
          name: deleting?.name ?? '',
        })}
        confirmLabel={t('Delete')}
        destructive
        onClose={() => setDeleting(null)}
        onConfirm={async () => {
          if (!deleting) return
          await api.agentDeletePhoneRule(teamId, deleting.id)
          await refresh()
        }}
      />
    </section>
  )
}
