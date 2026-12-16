import { useEffect, useState } from 'react'
import { useLocation, useNavigate } from 'react-router'
import { Alert } from '@/components/ui/Alert'
import { Button } from '@/components/ui/Button'
import { apiUrl } from '@/lib/api-client'
import { GmailSyncSection } from './GmailSyncSection'
import { useDisconnectGmail, useGmailConnection } from './gmail.queries'
import type { GmailDisconnectResult } from './gmail.types'

const statusLabels = {
  CONNECTED: 'Conectada',
  REAUTH_REQUIRED: 'Reautorización necesaria',
  REVOKED: 'Revocada',
} as const

const googlePermissionsUrl = 'https://myaccount.google.com/permissions'

const disconnectMessages: Record<GmailDisconnectResult, { text: string; manualRevocation: boolean }> = {
  REMOTE_REVOCATION_CONFIRMED: {
    text: 'Gmail desconectado. Google ha confirmado la revocación del acceso.',
    manualRevocation: false,
  },
  TOKEN_ALREADY_REVOKED: {
    text: 'Gmail desconectado. El acceso ya estaba revocado en Google.',
    manualRevocation: false,
  },
  CREDENTIALS_ABSENT: {
    text: 'Gmail desconectado. No había credenciales activas que revocar en Google.',
    manualRevocation: false,
  },
  REMOTE_REVOCATION_UNCONFIRMED: {
    text: 'Gmail desconectado en Fluxis AI, pero Google no confirmó la revocación del acceso.',
    manualRevocation: true,
  },
  CREDENTIAL_READ_ERROR: {
    text: 'Gmail desconectado en Fluxis AI, pero no se pudieron leer las credenciales para revocarlas en Google.',
    manualRevocation: true,
  },
}

export function GmailConnectionPanel() {
  const connection = useGmailConnection()
  const disconnect = useDisconnectGmail()
  const location = useLocation()
  const navigate = useNavigate()
  const [error, setError] = useState<string | null>(null)
  const [disconnectResult, setDisconnectResult] = useState<GmailDisconnectResult | null>(null)
  // The OAuth callback result is read once and then removed from the URL, so a reload or a
  // later disconnect does not show a stale message.
  const [callbackResult, setCallbackResult] = useState(() => new URLSearchParams(location.search).get('gmail'))

  useEffect(() => {
    const params = new URLSearchParams(location.search)
    if (!params.has('gmail')) return
    params.delete('gmail')
    const search = params.toString()
    void navigate({ pathname: location.pathname, search: search ? `?${search}` : '' }, { replace: true })
  }, [location.pathname, location.search, navigate])

  if (connection.isPending) return <section aria-label="Gmail" role="status">Cargando conexión de Gmail...</section>
  if (connection.isError) return <Alert variant="error">No se pudo consultar la conexión de Gmail.</Alert>

  const callbackMessage = callbackResult === 'connected' && connection.data?.status === 'CONNECTED'
    ? 'La cuenta de Google se ha conectado.'
    : callbackResult === 'conflict'
      ? 'La cuenta de Google no coincide con la identidad conectada.'
      : callbackResult === 'error'
        ? 'No se pudo completar la autorización de Google.'
        : null
  const current = connection.data
  // REAUTH_REQUIRED must be authorized again with the same Google identity. A REVOKED
  // connection can link any identity, so it is offered as a new connection.
  const needsAuthorization = current?.status === 'REAUTH_REQUIRED' || current?.status === 'REVOKED'
  const authorizeLabel = current?.status === 'REAUTH_REQUIRED' ? 'Reautorizar Google' : 'Conectar Google'

  async function handleDisconnect() {
    setError(null)
    setDisconnectResult(null)
    setCallbackResult(null)
    try {
      setDisconnectResult(await disconnect.mutateAsync())
    } catch {
      setError('No se pudo completar la desconexión local.')
    }
  }

  return (
    <section className="rounded-2xl border border-slate-200 bg-white p-5" aria-labelledby="gmail-title">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <p className="text-sm font-semibold uppercase tracking-wide text-indigo-700">Gmail</p>
          <h2 id="gmail-title" className="mt-1 text-xl font-semibold text-slate-950">Conexión de Google</h2>
          <p className="mt-1 text-sm text-slate-500">Solo se muestra el estado. Las credenciales permanecen en el backend.</p>
        </div>
        {!current || needsAuthorization ? (
          <a className="inline-flex min-h-10 items-center rounded-lg bg-indigo-600 px-4 py-2 text-sm font-semibold text-white hover:bg-indigo-700" href={apiUrl('/gmail/oauth/start')}>
            {authorizeLabel}
          </a>
        ) : (
          <Button disabled={disconnect.isPending} onClick={() => void handleDisconnect()} variant="quiet">
            {disconnect.isPending ? 'Desconectando…' : 'Desconectar'}
          </Button>
        )}
      </div>
      {callbackMessage && <Alert className="mt-4" variant={callbackResult === 'connected' ? 'success' : 'error'}>{callbackMessage}</Alert>}
      {disconnectResult && (
        <Alert className="mt-4" variant={disconnectMessages[disconnectResult].manualRevocation ? 'error' : 'success'}>
          <p>{disconnectMessages[disconnectResult].text}</p>
          {disconnectMessages[disconnectResult].manualRevocation && (
            <p className="mt-1">
              Revoca el acceso manualmente en{' '}
              <a className="font-semibold underline" href={googlePermissionsUrl} target="_blank" rel="noreferrer">
                tu cuenta de Google (Seguridad &gt; Aplicaciones de terceros)
              </a>{' '}
              y elimina «Fluxis AI».
            </p>
          )}
        </Alert>
      )}
      {error && <Alert className="mt-4" variant="error">{error}</Alert>}
      {current ? (
        <dl className="mt-4 grid gap-3 text-sm sm:grid-cols-2">
          <div><dt className="text-slate-500">Estado</dt><dd className="font-semibold text-slate-900">{statusLabels[current.status]}</dd></div>
          {/* The backend sends no email for a REVOKED connection. */}
          {current.accountEmail !== null && (
            <div><dt className="text-slate-500">Cuenta</dt><dd className="font-semibold text-slate-900">{current.accountEmail}</dd></div>
          )}
        </dl>
      ) : <p className="mt-4 text-sm text-slate-500">No hay ninguna cuenta de Google conectada.</p>}
      {/* REVOKED has no synced data (deleted on disconnect); REAUTH_REQUIRED keeps it, read-only. */}
      {current && current.status !== 'REVOKED' && <GmailSyncSection canSync={current.status === 'CONNECTED'} />}
    </section>
  )
}
