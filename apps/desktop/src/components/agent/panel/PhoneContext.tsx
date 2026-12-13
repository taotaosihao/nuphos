import { ChevronRight, Smartphone } from 'lucide-react'

import { t } from '../../../i18n'
import { splitPhoneContext } from '../../../lib/phoneContext'

import type { ReactNode } from 'react'

export function PhoneContext({
  text,
  children,
}: {
  text: string
  children: (body: string) => ReactNode
}) {
  const context = splitPhoneContext(text)

  if (!context) return <>{children(text)}</>

  const label = (
    <>
      <Smartphone size={14} className="shrink-0" aria-hidden />
      <span className="shrink-0">{t('Screen context')}</span>
      <span className="truncate" title={context.source}>
        {context.source}
      </span>
    </>
  )
  const row = 'flex min-w-0 items-center gap-1.5 text-xs text-secondary'

  return (
    <div className="min-w-0 space-y-1.5">
      {context.question && children(context.question)}
      {context.content ? (
        <details className="group/screen min-w-0">
          <summary className={`${row} cursor-pointer list-none rounded py-1 hover:text-main`}>
            {label}
            <ChevronRight size={12} aria-hidden className="shrink-0 group-open/screen:rotate-90" />
          </summary>
          <div className="selectable mt-1 max-h-56 overflow-auto whitespace-pre-wrap break-words rounded-lg bg-state-selected p-2.5 text-[13px] leading-5 text-main">
            {context.content}
          </div>
        </details>
      ) : (
        <div className={row}>{label}</div>
      )}
    </div>
  )
}
