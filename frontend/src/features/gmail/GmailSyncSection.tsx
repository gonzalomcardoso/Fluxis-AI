import { useState } from 'react'
import { Alert } from '@/components/ui/Alert'
import { Button } from '@/components/ui/Button'
import { ApiError } from '@/lib/api-error'
import { useGmailSyncStatus, useSyncGmail } from './gmail.queries'
import type { GmailSyncResult } from './gmail.types'

const failureMessages: Record<string, string> = {
  REAUTH_REQUIRED: 'Google ya no permite el acceso a esta cuenta. Reautoriza Google para volver a sincronizar.',
  NOT_CONNECTED: 'No hay ninguna cuenta de Google conectada.',
  GMAIL_RATE_LIMITED: 'Gmail ha limitado las peticiones. Inténtalo de nuevo en unos minutos.',
  GMAIL_UNAVAILABLE: 'Gmail no está disponible ahora mismo. Inténtalo más tarde.',
  TOKEN_REFRESH_UNAVAILABLE: 'Google no está disponible ahora mismo. Inténtalo más tarde.',
  GMAIL_NOT_AVAILABLE_FOR_ACCOUNT: 'Esta cuenta de Google no tiene un buzón de Gmail.',
}

const defaultFailureMessage = 'No se pudo completar la sincronización.'

function formatDateTime(value: string): string {
  return new Intl.DateTimeFormat('es-ES', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(value))
}

function resultMessage(result: GmailSyncResult): string {
  if (result.status === 'FAILED') {
    return failureMessages[result.errorCode ?? ''] ?? defaultFailureMessage
  }
  const parts = [`Sincronización completada: ${result.inserted} ${result.inserted === 1 ? 'mensaje nuevo' : 'mensajes nuevos'}.`]
  if (result.limitReached) {
    parts.push(result.mode === 'FULL'
      ? `Se han importado los ${result.processed} mensajes más recientes; los anteriores no se importan.`
      : 'Quedan mensajes nuevos por importar: vuelve a sincronizar.')
  }
  return parts.join(' ')
}

interface GmailSyncSectionProps {
  // Only a CONNECTED account can sync; REAUTH_REQUIRED keeps its records visible.
  canSync: boolean
  // Called when the user starts a sync, before the request (the panel clears the OAuth
  // callback message, decision 11 C).
  onSyncStart?: () => void
}

export function GmailSyncSection({ canSync, onSyncStart }: GmailSyncSectionProps) {
  const status = useGmailSyncStatus(true)
  const sync = useSyncGmail()
  const [result, setResult] = useState<GmailSyncResult | null>(null)
  const [error, setError] = useState<string | null>(null)

  async function handleSync() {
    onSyncStart?.()
    setResult(null)
    setError(null)
    try {
      setResult(await sync.mutateAsync())
    } catch (caught) {
      // 409 carries a message for the user (sync in progress, reauthorization needed).
      setError(caught instanceof ApiError && caught.status === 409 ? caught.message : defaultFailureMessage)
    }
  }

  const current = status.data

  return (
    <div className="mt-5 border-t border-slate-200 pt-4" aria-labelledby="gmail-sync-title">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <h3 id="gmail-sync-title" className="text-base font-semibold text-slate-950">Sincronización de Gmail</h3>
          {current && (
            <p className="mt-1 text-sm text-slate-500">
              Solo se guardan remitente, asunto, fecha y etiquetas de los últimos {current.retentionDays} días,
              hasta {current.maxMessagesPerRun} mensajes por sincronización.
            </p>
          )}
        </div>
        {canSync && (
          <Button disabled={sync.isPending} onClick={() => void handleSync()} variant="quiet">
            {sync.isPending ? 'Sincronizando…' : 'Sincronizar ahora'}
          </Button>
        )}
      </div>
      {status.isError && <Alert className="mt-3" variant="error">No se pudo consultar la sincronización de Gmail.</Alert>}
      {result && <Alert className="mt-3" variant={result.status === 'SUCCEEDED' ? 'success' : 'error'}>{resultMessage(result)}</Alert>}
      {error && <Alert className="mt-3" variant="error">{error}</Alert>}
      {current && (
        <dl className="mt-3 grid gap-3 text-sm sm:grid-cols-2">
          <div><dt className="text-slate-500">Mensajes guardados</dt><dd className="font-semibold text-slate-900">{current.storedMessages}</dd></div>
          <div>
            <dt className="text-slate-500">Última sincronización correcta</dt>
            <dd className="font-semibold text-slate-900">{current.lastSuccessAt ? formatDateTime(current.lastSuccessAt) : 'Nunca'}</dd>
          </div>
        </dl>
      )}
    </div>
  )
}
