import { useEffect, useId, useRef, useState, type KeyboardEvent } from 'react'
import { Button } from '@/components/ui/Button'
import { getGmailConnection } from './gmail.api'
import type { GmailConnectionStatus } from './gmail.types'

export const googlePermissionsUrl = 'https://myaccount.google.com/permissions'

/** A connection that can be disconnected: CONNECTED, or REAUTH_REQUIRED (Day 17 phase 3, decision 1 = B). */
export type DisconnectableConnection = Extract<GmailConnectionStatus, { status: 'CONNECTED' | 'REAUTH_REQUIRED' }>

export function isDisconnectable(connection: GmailConnectionStatus | null | undefined): connection is DisconnectableConnection {
  return connection?.status === 'CONNECTED' || connection?.status === 'REAUTH_REQUIRED'
}

type View =
  | { kind: 'checking' }
  | { kind: 'check-failed' }
  | { kind: 'ready'; connection: DisconnectableConnection }
  | { kind: 'revoked' }
  | { kind: 'none' }
  | { kind: 'changed' }

function viewFor(connection: GmailConnectionStatus | null): View {
  if (connection === null) return { kind: 'none' }
  if (connection.status === 'REVOKED') return { kind: 'revoked' }
  return { kind: 'ready', connection }
}

// Decision 3 = (a): the DELETE is sent only if the status and the identity are still the ones
// the user confirmed. Another tab may have disconnected, reauthorized or linked another account.
function isSameConnection(opened: DisconnectableConnection, latest: GmailConnectionStatus | null): boolean {
  return latest !== null
    && latest.status === opened.status
    && latest.accountEmail === opened.accountEmail
    && latest.connectedAt === opened.connectedAt
}

const messages = {
  checking: 'Comprobando el estado de la conexión…',
  checkFailed: 'No se pudo comprobar el estado de la conexión. No se ha desconectado nada.',
  revoked: 'Esta cuenta ya estaba desconectada, quizá desde otra pestaña. No se ha enviado ninguna desconexión.',
  none: 'No hay ninguna cuenta de Google conectada. No se ha enviado ninguna desconexión.',
  changed: 'La conexión ha cambiado desde que abriste este aviso, quizá desde otra pestaña. No se ha enviado ninguna desconexión. Revisa el estado antes de volver a intentarlo.',
  restartsEmpty: 'Si vuelves a conectar, la sincronización empezará desde cero.',
} as const

interface GmailDisconnectDialogProps {
  /** Closes the dialog without any change. */
  onClose: () => void
  /** Sends the disconnect; called only after the second check confirmed the same connection. */
  onConfirm: (connection: DisconnectableConnection) => Promise<void>
  /** Receives every successful status check, so the panel shows the current state. */
  onStatusChecked: (connection: GmailConnectionStatus | null) => void
}

export function GmailDisconnectDialog({ onClose, onConfirm, onStatusChecked }: GmailDisconnectDialogProps) {
  const [view, setView] = useState<View>({ kind: 'checking' })
  const [isSubmitting, setIsSubmitting] = useState(false)
  const dialogRef = useRef<HTMLDivElement>(null)
  const aliveRef = useRef(false)
  const checkStartedRef = useRef(false)
  const titleId = useId()
  const descriptionId = useId()

  // The status is read directly, not by refetching the shared query: a failed read must not
  // put the panel in error state (the panel would replace itself and unmount this dialog).
  async function readStatus(): Promise<{ ok: true; connection: GmailConnectionStatus | null } | { ok: false }> {
    try {
      const connection = await getGmailConnection()
      if (aliveRef.current) onStatusChecked(connection)
      return { ok: true, connection }
    } catch {
      return { ok: false }
    }
  }

  async function checkOnOpen() {
    const status = await readStatus()
    if (!aliveRef.current) return
    setView(status.ok ? viewFor(status.connection) : { kind: 'check-failed' })
  }

  useEffect(() => {
    aliveRef.current = true
    dialogRef.current?.querySelector<HTMLButtonElement>('[data-dialog-cancel]')?.focus()
    // One check per opening, also under StrictMode (which runs effects twice in development).
    if (!checkStartedRef.current) {
      checkStartedRef.current = true
      void checkOnOpen()
    }
    return () => {
      aliveRef.current = false
    }
    // Runs once per opening: the dialog is mounted when it opens and unmounted when it closes.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  function retry() {
    setView({ kind: 'checking' })
    void checkOnOpen()
  }

  async function confirm(opened: DisconnectableConnection) {
    setIsSubmitting(true)
    const latest = await readStatus()
    if (!aliveRef.current) return
    if (!latest.ok) {
      setIsSubmitting(false)
      setView({ kind: 'check-failed' })
      return
    }
    if (!isSameConnection(opened, latest.connection)) {
      setIsSubmitting(false)
      setView({ kind: 'changed' })
      return
    }
    try {
      await onConfirm(opened)
    } finally {
      if (aliveRef.current) setIsSubmitting(false)
    }
  }

  function handleKeyDown(event: KeyboardEvent<HTMLDivElement>) {
    if (event.key === 'Escape') {
      event.preventDefault()
      event.stopPropagation()
      if (!isSubmitting) onClose()
      return
    }
    if (event.key !== 'Tab') return
    // Keeps the focus inside the dialog while it is open.
    const focusable = Array.from(
      dialogRef.current?.querySelectorAll<HTMLElement>('button:not([disabled]), a[href]') ?? [],
    )
    const first = focusable[0]
    const last = focusable[focusable.length - 1]
    if (!first || !last) {
      event.preventDefault()
      return
    }
    if (event.shiftKey && document.activeElement === first) {
      event.preventDefault()
      last.focus()
    } else if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault()
      first.focus()
    }
  }

  const ready = view.kind === 'ready' ? view.connection : null
  const isFinal = view.kind === 'revoked' || view.kind === 'none' || view.kind === 'changed'

  return (
    <div className="fixed inset-0 z-40 flex items-center justify-center bg-slate-900/40 p-4">
      <div
        ref={dialogRef}
        role="alertdialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={descriptionId}
        className="w-full max-w-lg rounded-2xl bg-white p-6 shadow-xl"
        onKeyDown={handleKeyDown}
      >
        <h3 id={titleId} className="text-lg font-semibold text-slate-950">
          {ready ? '¿Desconectar Gmail?' : 'Desconectar Gmail'}
        </h3>
        <div id={descriptionId} className="mt-3 space-y-2 text-sm text-slate-700">
          {view.kind === 'checking' && <p role="status">{messages.checking}</p>}
          {view.kind === 'check-failed' && <p role="alert">{messages.checkFailed}</p>}
          {view.kind === 'revoked' && <p>{messages.revoked}</p>}
          {view.kind === 'none' && <p>{messages.none}</p>}
          {view.kind === 'changed' && <p role="alert">{messages.changed}</p>}
          {ready?.status === 'CONNECTED' && (
            <>
              <p>Se desconectará la cuenta <strong>{ready.accountEmail}</strong>.</p>
              <p>
                Se borrarán de Fluxis AI las credenciales de Google y los correos sincronizados (remitente, asunto y
                fecha). <strong>Este borrado es irreversible.</strong>
              </p>
              <p>
                Se pedirá a Google que revoque el acceso de Fluxis AI. El resultado se mostrará al terminar; si Google
                no lo confirma, te indicaremos cómo revocarlo a mano.
              </p>
              <p>{messages.restartsEmpty}</p>
            </>
          )}
          {ready?.status === 'REAUTH_REQUIRED' && (
            <>
              <p>Se desconectará la cuenta <strong>{ready.accountEmail}</strong>.</p>
              <p>
                Se borrarán de Fluxis AI los correos sincronizados (remitente, asunto y fecha) y los datos de la
                conexión. <strong>Este borrado es irreversible.</strong>
              </p>
              <p>
                Esta conexión necesita reautorización: Fluxis AI ya no tiene credenciales válidas y no puede pedir a
                Google que revoque el acceso.
              </p>
              <p>
                Si «Fluxis AI» sigue apareciendo en tu cuenta de Google, quita el permiso a mano en{' '}
                <a className="font-semibold underline" href={googlePermissionsUrl} target="_blank" rel="noreferrer">
                  tu cuenta de Google (Seguridad &gt; Aplicaciones de terceros)
                </a>
                .
              </p>
              <p>{messages.restartsEmpty}</p>
            </>
          )}
        </div>
        <div className="mt-6 flex flex-wrap justify-end gap-2">
          {view.kind === 'check-failed' && (
            <Button onClick={retry} type="button" variant="secondary">Reintentar</Button>
          )}
          <Button data-dialog-cancel disabled={isSubmitting} onClick={onClose} type="button" variant="secondary">
            {isFinal ? 'Cerrar' : 'Cancelar'}
          </Button>
          {ready && (
            <Button disabled={isSubmitting} onClick={() => void confirm(ready)} type="button">
              {isSubmitting ? 'Desconectando…' : 'Desconectar y borrar'}
            </Button>
          )}
        </div>
      </div>
    </div>
  )
}
