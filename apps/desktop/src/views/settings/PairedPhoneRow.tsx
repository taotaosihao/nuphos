import { useQueryClient } from '@tanstack/react-query'
import { Smartphone } from 'lucide-react'
import { useState } from 'react'

import { api } from '../../api'
import { ConfirmDialog } from '../../components/ConfirmDialog'
import { Button } from '../../components/ui/button'
import { InlineRename } from '../../components/ui/inline-rename'
import { t } from '../../i18n'

import type { AgentDevice } from '../../api'

export function PairedPhoneRow({
  device,
  teamId,
  onChanged,
}: {
  device: AgentDevice
  teamId: string
  onChanged: () => void
}) {
  const [editing, setEditing] = useState(false)
  const [confirm, setConfirm] = useState(false)
  const client = useQueryClient()
  const changed = () => {
    onChanged()
    void client.invalidateQueries({ queryKey: ['conversation-phone'] })
  }
  const unpair = async () => {
    await api.deviceRemove(device.deviceId, teamId)
    changed()
  }

  return (
    <li className="flex items-center gap-3 py-3 text-[13px]">
      <Smartphone className="h-5 w-5 shrink-0 text-secondary" />
      <div className="min-w-0 flex-1">
        <InlineRename
          value={device.label}
          canEdit={device.access === 'owner'}
          editing={editing}
          onEditingChange={setEditing}
          ariaLabel={t('Phone name')}
          maxLength={200}
          className="max-w-full font-medium text-main"
          errorTitle={t('Could not update the device')}
          onSave={async (label) => {
            await api.boxRename(device.deviceId, teamId, label)
            changed()
          }}
        />
        <div className="text-xs text-tertiary">
          {t('Android phone')} · {device.deviceId.slice(-8)} ·{' '}
          {device.online ? t('Online') : t('Offline')}
        </div>
      </div>
      {device.access === 'owner' && (
        <>
          <Button size="sm" variant="ghost" onClick={() => setEditing(true)}>
            {t('Rename')}
          </Button>
          <Button size="sm" variant="secondary" onClick={() => setConfirm(true)}>
            {t('Unpair')}
          </Button>
          <ConfirmDialog
            open={confirm}
            title={t('Disconnect {name}?', { name: device.label })}
            description={t('Control will stop. Pair this phone again to use it in Nuphos.')}
            destructive
            confirmLabel={t('Unpair')}
            onClose={() => setConfirm(false)}
            onConfirm={unpair}
          />
        </>
      )}
    </li>
  )
}
