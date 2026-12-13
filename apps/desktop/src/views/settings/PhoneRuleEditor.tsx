import { useId, useState } from 'react'

import { decideErrorToast } from '../../api'
import { Modal } from '../../components/Modal'
import { Button } from '../../components/ui/button'
import { AppSelect } from '../../components/ui/select'
import { t } from '../../i18n'
import { viewerTimeZone } from '../triggers/cronTime'

import { PackageField, PhoneEventFields } from './PhoneEventFields'
import { Field } from './shared'
import { inputClasses } from './styles'

import type { AgentDevice } from '../../api'
import type {
  CreatePhoneRuleInput,
  PhoneRule,
  PhoneRuleCondition,
} from '../../api/phone-rule-types'

function initialCondition(type: string): PhoneRuleCondition {
  switch (type) {
    case 'notification':
      return { type, packageName: '', cooldownSeconds: 60 }
    case 'charging':
      return { type, charging: true }
    case 'wifi':
    case 'bluetooth':
      return { type, connected: true }
    case 'headset':
      return { type, plugged: true }
    case 'battery':
      return { type, percent: 20, direction: 'below' }
    case 'display':
      return { type, state: 'on' }
    case 'app_open':
      return { type, packageName: '' }
    case 'geofence':
      return { type, latitude: NaN, longitude: NaN, radiusMeters: 150, entering: true }
    default:
      return { type: 'cron', expression: '0 9 * * *', timeZone: viewerTimeZone() }
  }
}

function conditionForSave(condition: PhoneRuleCondition): PhoneRuleCondition {
  if (condition.type === 'cron') {
    const timeZone = condition.timeZone?.trim()

    return {
      ...condition,
      expression: condition.expression.trim(),
      timeZone: timeZone === '' ? undefined : timeZone,
    }
  }
  if (condition.type === 'notification' || condition.type === 'app_open')
    return { ...condition, packageName: condition.packageName.trim() }
  if (condition.type === 'wifi' && condition.ssid === '') return { ...condition, ssid: undefined }
  if (condition.type === 'bluetooth' && condition.deviceName === '')
    return { ...condition, deviceName: undefined }

  return condition
}

function PhoneRuleConditionFields({
  condition,
  onChange,
}: {
  condition: PhoneRuleCondition
  onChange: (condition: PhoneRuleCondition) => void
}) {
  switch (condition.type) {
    case 'cron':
      return (
        <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <Field
            label={t('Cron expression')}
            hint={t('For example, 0 9 * * * runs daily at 09:00.')}
          >
            <input
              className={inputClasses}
              value={condition.expression}
              required
              maxLength={100}
              onChange={(event) => onChange({ ...condition, expression: event.target.value })}
            />
          </Field>
          <Field label={t('Time zone')}>
            <input
              className={inputClasses}
              value={condition.timeZone ?? ''}
              maxLength={100}
              placeholder="UTC"
              onChange={(event) => onChange({ ...condition, timeZone: event.target.value })}
            />
          </Field>
        </div>
      )
    case 'notification':
      return (
        <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <PackageField
            value={condition.packageName}
            onChange={(packageName) => onChange({ ...condition, packageName })}
          />
          <Field label={t('Cooldown (seconds)')}>
            <input
              className={inputClasses}
              type="number"
              min={1}
              max={86_400}
              placeholder="60"
              value={condition.cooldownSeconds ?? ''}
              onChange={(event) =>
                onChange({
                  ...condition,
                  cooldownSeconds:
                    event.target.value === '' ? undefined : event.target.valueAsNumber,
                })
              }
            />
          </Field>
        </div>
      )
    case 'charging':
      return (
        <Field label={t('Charging event')}>
          <AppSelect
            ariaLabel={t('Charging event')}
            value={condition.charging ? 'start' : 'stop'}
            options={[
              { value: 'start', label: t('When charging starts') },
              { value: 'stop', label: t('When charging stops') },
            ]}
            onValueChange={(value) => onChange({ ...condition, charging: value === 'start' })}
          />
        </Field>
      )
    case 'wifi':
    case 'bluetooth':
    case 'headset':
    case 'battery':
    case 'display':
    case 'app_open':
    case 'geofence':
      return <PhoneEventFields condition={condition} onChange={onChange} />
  }
}

export function PhoneRuleEditor({
  rule,
  phones,
  onClose,
  onSave,
}: {
  rule?: PhoneRule
  phones: AgentDevice[]
  onClose: () => void
  onSave: (input: CreatePhoneRuleInput) => Promise<void>
}) {
  const formId = useId()
  const [draft, setDraft] = useState<CreatePhoneRuleInput>(
    () =>
      rule ?? {
        name: '',
        instructions: '',
        deviceId: phones.length === 1 ? phones[0].deviceId : '',
        condition: initialCondition('cron'),
      },
  )
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const { name, instructions, deviceId, condition } = draft
  const phoneOptions = phones.map((phone) => ({
    value: phone.deviceId,
    label: `${phone.label} · ${phone.deviceId.slice(-8)}`,
  }))
  const hasPhone = phones.some((phone) => phone.deviceId === deviceId)

  if (rule && !hasPhone)
    phoneOptions.push({ value: rule.deviceId, label: t('Phone no longer paired') })

  const canSave = (rule !== undefined || hasPhone) && name.trim() && instructions.trim()
  const choicesLocked = rule !== undefined || saving

  async function submit() {
    if (!canSave || saving) return
    setSaving(true)
    setError(null)
    try {
      await onSave({
        deviceId,
        name: name.trim(),
        instructions: instructions.trim(),
        condition: conditionForSave(condition),
      })
    } catch (err) {
      const detail = decideErrorToast(err)

      setError(detail.action === 'show' ? detail.description : t('Could not save the phone rule.'))
    } finally {
      setSaving(false)
    }
  }

  return (
    <Modal
      open
      title={rule ? t('Edit phone rule') : t('New phone rule')}
      description={rule ? undefined : t('This rule will run in its own private Task.')}
      width={480}
      onClose={saving ? undefined : onClose}
      closeOnBackdrop={false}
      footer={
        <div className="flex justify-end gap-2 border-t border-line-control px-5 py-3">
          <Button type="button" size="sm" variant="secondary" disabled={saving} onClick={onClose}>
            {t('Cancel')}
          </Button>
          <Button form={formId} type="submit" size="sm" disabled={!canSave || saving}>
            {saving ? t('Saving…') : t('Save')}
          </Button>
        </div>
      }
    >
      <form
        id={formId}
        onSubmit={(event) => {
          event.preventDefault()
          void submit()
        }}
      >
        <fieldset disabled={saving} className="space-y-4 px-5 pb-4">
          <Field label={t('Name')}>
            <input
              className={inputClasses}
              maxLength={100}
              required
              value={name}
              onChange={(event) => setDraft({ ...draft, name: event.target.value })}
            />
          </Field>
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <Field label={t('Phone')}>
              <AppSelect
                ariaLabel={t('Phone')}
                value={deviceId}
                options={phoneOptions}
                placeholder={t('Choose a phone to control')}
                disabled={choicesLocked}
                onValueChange={(nextDeviceId) => setDraft({ ...draft, deviceId: nextDeviceId })}
              />
            </Field>
            <Field label={t('Trigger')}>
              <AppSelect
                ariaLabel={t('Trigger')}
                value={condition.type}
                options={[
                  { value: 'cron', label: t('Schedule') },
                  { value: 'notification', label: t('App notification') },
                  { value: 'charging', label: t('Charging') },
                  { value: 'wifi', label: t('Wi-Fi') },
                  { value: 'bluetooth', label: t('Bluetooth') },
                  { value: 'headset', label: t('Wired headset') },
                  { value: 'battery', label: t('Battery threshold') },
                  { value: 'display', label: t('Screen state') },
                  { value: 'app_open', label: t('App opened') },
                  { value: 'geofence', label: t('Geofence') },
                ]}
                disabled={choicesLocked}
                onValueChange={(type) => setDraft({ ...draft, condition: initialCondition(type) })}
              />
            </Field>
          </div>
          <PhoneRuleConditionFields
            condition={condition}
            onChange={(nextCondition) => setDraft({ ...draft, condition: nextCondition })}
          />
          <Field label={t('Task instructions')}>
            <textarea
              className={`${inputClasses} h-auto min-h-20 resize-y py-2`}
              rows={3}
              maxLength={3000}
              required
              value={instructions}
              onChange={(event) => setDraft({ ...draft, instructions: event.target.value })}
            />
          </Field>
          {error && (
            <p role="alert" className="text-xs text-error">
              {error}
            </p>
          )}
        </fieldset>
      </form>
    </Modal>
  )
}
