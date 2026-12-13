import { Smartphone } from 'lucide-react'

import { t } from '../../../i18n'
import { MenuCheckboxItem, MenuItem } from '../../ui/menu'

import { buildDeviceCredentialSections } from './credentialSections'

import type { CredentialSelectorControl } from './credentialSections'
import type { useConversationPhone } from './useConversationPhone'

export function DeviceOptions({
  options,
  value,
  unseen,
  onChange,
}: Pick<CredentialSelectorControl, 'options' | 'value' | 'unseen' | 'onChange'>) {
  return (
    <>
      {buildDeviceCredentialSections(options.devices, value.deviceIds)
        .flatMap((section) => section.items)
        .map((device) => (
          <MenuCheckboxItem
            key={device.id}
            checked={value.deviceIds.includes(device.id)}
            onCheckedChange={(checked) =>
              onChange({
                ...value,
                deviceIds: checked
                  ? [...value.deviceIds, device.id]
                  : value.deviceIds.filter((id) => id !== device.id),
              })
            }
          >
            <span className="min-w-0 flex-1">
              <span className="block truncate text-[12.5px] text-main">{device.label}</span>
              <span className="block text-[11.5px] text-tertiary">{device.sublabel}</span>
            </span>
            {unseen?.deviceIds.includes(device.id) && (
              <span className="text-[10px] text-primary">{t('New')}</span>
            )}
          </MenuCheckboxItem>
        ))}
    </>
  )
}

// Phone grants use the Bot's control endpoint, never the computer execution allowlist.
export function PhoneAccessOptions({
  access,
  onSelect,
}: {
  access: ReturnType<typeof useConversationPhone>
  onSelect: (id: string | null) => void
}) {
  const { query, save, phones, state, selected, automatic } = access
  const active = selected ?? automatic

  return (
    <>
      {query.isError ? (
        <MenuItem closeOnClick={false} onClick={() => void query.refetch()}>
          {t('Unavailable')} · {t('Retry')}
        </MenuItem>
      ) : (
        phones.map((phone) => (
          <MenuCheckboxItem
            key={phone.deviceId}
            checked={active?.deviceId === phone.deviceId}
            disabled={save.isPending}
            onCheckedChange={(checked) => onSelect(checked ? phone.deviceId : null)}
          >
            <span className="flex items-center gap-2 text-[12.5px]">
              <span className="min-w-0 flex-1 truncate">{phone.label}</span>
              {automatic?.deviceId === phone.deviceId && (
                <span className="text-[11px] text-tertiary">{t('Auto')}</span>
              )}
              <span className="shrink-0 text-[11.5px] text-secondary">{state[phone.state]}</span>
            </span>
            <span className="flex items-center gap-1 text-[11.5px] text-tertiary">
              <Smartphone className="size-3" aria-hidden /> Android
              {phones.length > 1 && ` · ${phone.deviceId.slice(-8)}`}
            </span>
          </MenuCheckboxItem>
        ))
      )}
      {automatic && !query.isError && (
        <MenuItem
          disabled={save.isPending}
          closeOnClick={false}
          onClick={() => save.mutate(automatic.deviceId)}
        >
          {t('Pin phone')}
        </MenuItem>
      )}
    </>
  )
}
