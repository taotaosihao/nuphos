import { AppSelect } from '../../components/ui/select'
import { t } from '../../i18n'

import { Field } from './shared'
import { inputClasses } from './styles'

import type { PhoneRuleCondition } from '../../api/phone-rule-types'

type EventCondition = Exclude<PhoneRuleCondition, { type: 'cron' | 'notification' | 'charging' }>

export function PackageField({ value, onChange }: { value: string; onChange: (value: string) => void }) {
  return (
    <Field label={t('Android app package')}>
      <input
        className={inputClasses}
        value={value}
        placeholder="com.example.app"
        maxLength={255}
        required
        onChange={(event) => onChange(event.target.value)}
      />
    </Field>
  )
}

function RuleNumberField({ label, value, min, max, step, onChange }: {
  label: string
  value: number
  min: number
  max: number
  step?: 'any'
  onChange: (value: number) => void
}) {
  return (
    <Field label={label}>
      <input
        className={inputClasses}
        type="number"
        value={Number.isFinite(value) ? value : ''}
        min={min}
        max={max}
        step={step}
        required
        onChange={(event) => onChange(event.target.valueAsNumber)}
      />
    </Field>
  )
}

export function PhoneEventFields({
  condition,
  onChange,
}: {
  condition: EventCondition
  onChange: (condition: EventCondition) => void
}) {
  switch (condition.type) {
    case 'wifi':
    case 'bluetooth':
      return (
        <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <Field label={t('Connection event')}>
            <AppSelect
              ariaLabel={t('Connection event')}
              value={condition.connected ? 'connected' : 'disconnected'}
              options={[
                { value: 'connected', label: t('Connected') },
                { value: 'disconnected', label: t('Disconnected') },
              ]}
              onValueChange={(value) => onChange({ ...condition, connected: value === 'connected' })}
            />
          </Field>
          {condition.type === 'wifi' ? (
            <Field label={t('Wi-Fi network name (optional)')} hint={t('Matching a Wi-Fi name requires precise location access at all times.')}>
              <input
                className={inputClasses}
                value={condition.ssid ?? ''}
                maxLength={32}
                onChange={(event) => onChange({ ...condition, ssid: event.target.value })}
              />
            </Field>
          ) : (
            <Field label={t('Bluetooth device name (optional)')} hint={t('Bluetooth triggers require Nearby devices permission on the phone.')}>
              <input
                className={inputClasses}
                value={condition.deviceName ?? ''}
                maxLength={248}
                onChange={(event) => onChange({ ...condition, deviceName: event.target.value })}
              />
            </Field>
          )}
        </div>
      )
    case 'headset':
      return (
        <Field label={t('Wired headset')}>
          <AppSelect
            ariaLabel={t('Wired headset')}
            value={condition.plugged ? 'plugged' : 'unplugged'}
            options={[
              { value: 'plugged', label: t('Headset plugged in') },
              { value: 'unplugged', label: t('Headset unplugged') },
            ]}
            onValueChange={(value) => onChange({ ...condition, plugged: value === 'plugged' })}
          />
        </Field>
      )
    case 'battery':
      return (
        <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <Field label={t('Battery direction')}>
            <AppSelect
              ariaLabel={t('Battery direction')}
              value={condition.direction}
              options={[
                { value: 'below', label: t('Falling') },
                { value: 'above', label: t('Rising') },
              ]}
              onValueChange={(value) => onChange({ ...condition, direction: value === 'above' ? 'above' : 'below' })}
            />
          </Field>
          <RuleNumberField label={t('Battery threshold (%)')} value={condition.percent} min={1} max={99}
            onChange={(percent) => onChange({ ...condition, percent })} />
        </div>
      )
    case 'display':
      return (
        <Field label={t('Screen state')}>
          <AppSelect
            ariaLabel={t('Screen state')}
            value={condition.state}
            options={[
              { value: 'on', label: t('Screen turns on') },
              { value: 'off', label: t('Screen turns off') },
              { value: 'unlock', label: t('Phone unlocks') },
            ]}
            onValueChange={(state) => {
              if (state === 'on' || state === 'off' || state === 'unlock') onChange({ ...condition, state })
            }}
          />
        </Field>
      )
    case 'app_open':
      return <PackageField value={condition.packageName} onChange={(packageName) => onChange({ ...condition, packageName })} />
    case 'geofence':
      return (
        <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <Field label={t('Area event')} hint={t('Geofencing requires precise location access at all times.')}>
            <AppSelect
              ariaLabel={t('Area event')}
              value={condition.entering ? 'enter' : 'exit'}
              options={[
                { value: 'enter', label: t('Enters the area') },
                { value: 'exit', label: t('Leaves the area') },
              ]}
              onValueChange={(value) => onChange({ ...condition, entering: value === 'enter' })}
            />
          </Field>
          <RuleNumberField label={t('Radius (m)')} value={condition.radiusMeters} min={50} max={100_000} step="any"
            onChange={(radiusMeters) => onChange({ ...condition, radiusMeters })} />
          <RuleNumberField label={t('Latitude')} value={condition.latitude} min={-90} max={90} step="any"
            onChange={(latitude) => onChange({ ...condition, latitude })} />
          <RuleNumberField label={t('Longitude')} value={condition.longitude} min={-180} max={180} step="any"
            onChange={(longitude) => onChange({ ...condition, longitude })} />
        </div>
      )
  }
}
