import { useEffect, useState } from 'react'

import { api, decideErrorToast } from '../../../api'
import { t } from '../../../i18n'
import { Modal } from '../../Modal'
import { Button } from '../../ui/button'

import type { ConversationPhone, PhonePreviewFrame } from '../../../api/window-session-access'

const PREVIEW_INTERVAL_MS = 2_000

type PreviewTarget = { sessionId: string; teamId: string; deviceId: string }
type PreviewResult = { frame: PhonePreviewFrame } | { error: string }

function PhonePreviewFrames({ sessionId, teamId, deviceId }: PreviewTarget) {
  const [result, setResult] = useState<PreviewResult | null>(null)
  const failed = result !== null && 'error' in result

  useEffect(() => {
    if (failed) return

    let closed = false

    async function pullFrame() {
      try {
        const frame = await api.agentConversationPhonePreview(sessionId, teamId, deviceId)

        if (closed) return
        setResult({ frame })
        timer = window.setTimeout(() => void pullFrame(), PREVIEW_INTERVAL_MS)
      } catch (error) {
        if (closed) return
        const detail = decideErrorToast(error)

        setResult({
          error:
            detail.action === 'show' ? detail.description : t('Could not load the virtual screen.'),
        })
      }
    }

    let timer = window.setTimeout(() => void pullFrame(), 0)

    return () => {
      closed = true
      window.clearTimeout(timer)
    }
  }, [sessionId, teamId, deviceId, failed])

  return (
    <div className="mx-5 mb-5 flex min-h-[150px] items-center justify-center rounded-lg bg-surface-sunken text-sm text-secondary">
      {result === null && <p role="status">{t('Loading preview…')}</p>}
      {result && 'error' in result && (
        <p className="p-4 text-center" role="alert">
          {result.error}
        </p>
      )}
      {result && 'frame' in result && (
        <img
          src={`data:${result.frame.mimeType};base64,${result.frame.imageBase64}`}
          width={result.frame.width}
          height={result.frame.height}
          alt={t('Virtual screen')}
          className="block h-auto max-h-[65vh] w-auto max-w-full object-contain"
          onError={() => setResult({ error: t('Could not display the virtual screen.') })}
        />
      )}
    </div>
  )
}

export function PhonePreviewControl({
  phone,
  sessionId,
  teamId,
}: Omit<PreviewTarget, 'deviceId'> & { phone: ConversationPhone }) {
  const [open, setOpen] = useState(false)

  return (
    <>
      <Button
        type="button"
        size="xs"
        variant="secondary"
        aria-label={t('Virtual screen preview')}
        onClick={() => setOpen(true)}
      >
        {t('Preview')}
      </Button>
      <Modal
        open={open}
        width={440}
        title={t('Virtual screen preview')}
        description={<span className="break-words">{phone.label}</span>}
        onClose={() => setOpen(false)}
        focusFirstControl={false}
      >
        {open && (
          <PhonePreviewFrames sessionId={sessionId} teamId={teamId} deviceId={phone.deviceId} />
        )}
      </Modal>
    </>
  )
}
