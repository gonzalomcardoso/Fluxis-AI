import { StrictMode } from 'react'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { GmailDisconnectDialog, type DisconnectableConnection } from './GmailDisconnectDialog'
import { getGmailConnection } from './gmail.api'
import type { GmailConnectionStatus } from './gmail.types'

vi.mock('./gmail.api', () => ({
  getGmailConnection: vi.fn(),
}))

const mockedGetGmailConnection = vi.mocked(getGmailConnection)

const base = { id: '00000000-0000-4000-8000-000000000001', provider: 'GOOGLE' as const, connectedAt: '2026-11-28T12:00:00Z' }
const connected: GmailConnectionStatus = {
  ...base, status: 'CONNECTED', providerAccountId: 'google-sub-123', accountEmail: 'person@example.test', grantedScopes: ['openid'], tokenExpiresAt: null,
}
const reauthRequired: GmailConnectionStatus = {
  ...base, status: 'REAUTH_REQUIRED', providerAccountId: null, accountEmail: 'person@example.test', grantedScopes: null, tokenExpiresAt: null,
}
const revoked: GmailConnectionStatus = {
  ...base, status: 'REVOKED', providerAccountId: null, accountEmail: null, grantedScopes: null, tokenExpiresAt: null,
}

function renderDialog({ strict = false } = {}) {
  const onClose = vi.fn()
  const onConfirm = vi.fn<(connection: DisconnectableConnection) => Promise<void>>().mockResolvedValue(undefined)
  const onStatusChecked = vi.fn()
  const dialog = <GmailDisconnectDialog onClose={onClose} onConfirm={onConfirm} onStatusChecked={onStatusChecked} />
  render(strict ? <StrictMode>{dialog}</StrictMode> : dialog)
  return { onClose, onConfirm, onStatusChecked }
}

describe('GmailDisconnectDialog', () => {
  beforeEach(() => {
    mockedGetGmailConnection.mockResolvedValue(connected)
  })

  it('is an accessible alert dialog with the focus on «Cancelar»', async () => {
    renderDialog()

    const dialog = screen.getByRole('alertdialog', { name: 'Desconectar Gmail' })
    expect(dialog).toHaveAttribute('aria-modal', 'true')
    expect(screen.getByRole('button', { name: 'Cancelar' })).toHaveFocus()
    expect(await screen.findByRole('alertdialog', { name: '¿Desconectar Gmail?' })).toBeInTheDocument()
  })

  it('offers no confirmation while the status is being checked', () => {
    mockedGetGmailConnection.mockReturnValue(new Promise(() => {}))

    renderDialog()

    expect(screen.getByText('Comprobando el estado de la conexión…')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Desconectar y borrar' })).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Cancelar' })).toBeInTheDocument()
  })

  it('checks the status once per opening, also under StrictMode', async () => {
    const { onStatusChecked } = renderDialog({ strict: true })

    await screen.findByRole('button', { name: 'Desconectar y borrar' })

    expect(mockedGetGmailConnection).toHaveBeenCalledTimes(1)
    expect(onStatusChecked).toHaveBeenCalledWith(connected)
  })

  it('shows the CONNECTED texts and confirms after checking the same connection again', async () => {
    const user = userEvent.setup()
    const { onConfirm } = renderDialog()

    const confirm = await screen.findByRole('button', { name: 'Desconectar y borrar' })
    const dialog = screen.getByRole('alertdialog')
    expect(dialog).toHaveTextContent('Se desconectará la cuenta person@example.test.')
    expect(dialog).toHaveTextContent('Se borrarán de Fluxis AI las credenciales de Google y los correos sincronizados (remitente, asunto y fecha). Este borrado es irreversible.')
    expect(dialog).toHaveTextContent('Se pedirá a Google que revoque el acceso de Fluxis AI. El resultado se mostrará al terminar; si Google no lo confirma, te indicaremos cómo revocarlo a mano.')
    expect(dialog).toHaveTextContent('Si vuelves a conectar, la sincronización empezará desde cero.')
    expect(dialog).not.toHaveTextContent(/\d+ correos/)

    await user.click(confirm)

    expect(mockedGetGmailConnection).toHaveBeenCalledTimes(2)
    expect(onConfirm).toHaveBeenCalledTimes(1)
    expect(onConfirm).toHaveBeenCalledWith(connected)
  })

  it('shows the REAUTH_REQUIRED variant and confirms it', async () => {
    const user = userEvent.setup()
    mockedGetGmailConnection.mockResolvedValue(reauthRequired)
    const { onConfirm } = renderDialog()

    const confirm = await screen.findByRole('button', { name: 'Desconectar y borrar' })
    const dialog = screen.getByRole('alertdialog')
    expect(dialog).toHaveTextContent('Se borrarán de Fluxis AI los correos sincronizados (remitente, asunto y fecha) y los datos de la conexión. Este borrado es irreversible.')
    expect(dialog).toHaveTextContent('Fluxis AI ya no tiene credenciales válidas y no puede pedir a Google que revoque el acceso.')
    expect(dialog).toHaveTextContent('quita el permiso a mano en tu cuenta de Google (Seguridad > Aplicaciones de terceros)')
    expect(dialog).toHaveTextContent('Si vuelves a conectar, la sincronización empezará desde cero.')
    expect(dialog).not.toHaveTextContent('Los correos guardados se conservan')
    expect(screen.getByRole('link', { name: /tu cuenta de Google/ })).toHaveAttribute('href', 'https://myaccount.google.com/permissions')

    await user.click(confirm)

    expect(onConfirm).toHaveBeenCalledWith(reauthRequired)
  })

  it.each([
    ['REVOKED', revoked, 'Esta cuenta ya estaba desconectada, quizá desde otra pestaña. No se ha enviado ninguna desconexión.'],
    ['no connection', null, 'No hay ninguna cuenta de Google conectada. No se ha enviado ninguna desconexión.'],
  ] as const)('explains %s and offers no confirmation', async (_label, status, text) => {
    mockedGetGmailConnection.mockResolvedValue(status)
    const { onConfirm, onStatusChecked } = renderDialog()

    expect(await screen.findByText(text)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Desconectar y borrar' })).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Cerrar' })).toBeInTheDocument()
    expect(onStatusChecked).toHaveBeenCalledWith(status)
    expect(onConfirm).not.toHaveBeenCalled()
  })

  it('shows the check error with «Reintentar» and no confirmation, then recovers', async () => {
    const user = userEvent.setup()
    mockedGetGmailConnection.mockRejectedValueOnce(new Error('network'))
    const { onConfirm, onStatusChecked } = renderDialog()

    expect(await screen.findByText('No se pudo comprobar el estado de la conexión. No se ha desconectado nada.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Desconectar y borrar' })).not.toBeInTheDocument()
    expect(onStatusChecked).not.toHaveBeenCalled()

    await user.click(screen.getByRole('button', { name: 'Reintentar' }))

    expect(await screen.findByRole('button', { name: 'Desconectar y borrar' })).toBeInTheDocument()
    expect(mockedGetGmailConnection).toHaveBeenCalledTimes(2)
    expect(onConfirm).not.toHaveBeenCalled()
  })

  it.each([
    ['the status (another tab disconnected)', connected, revoked],
    ['the status (another tab removed the connection)', connected, null],
    ['the status (CONNECTED became REAUTH_REQUIRED)', connected, reauthRequired],
    ['the status (REAUTH_REQUIRED was authorized again)', reauthRequired, connected],
    ['the account email', connected, { ...connected, accountEmail: 'other@example.test' }],
    ['the connection date', connected, { ...connected, connectedAt: '2026-12-16T10:00:00Z' }],
  ] as const)('sends no disconnect when %s changed before confirming', async (_label, opened, latest) => {
    const user = userEvent.setup()
    mockedGetGmailConnection.mockResolvedValueOnce(opened).mockResolvedValueOnce(latest)
    const { onConfirm, onStatusChecked } = renderDialog()

    await user.click(await screen.findByRole('button', { name: 'Desconectar y borrar' }))

    expect(await screen.findByText(/La conexión ha cambiado desde que abriste este aviso/)).toBeInTheDocument()
    expect(onConfirm).not.toHaveBeenCalled()
    expect(onStatusChecked).toHaveBeenLastCalledWith(latest)
    expect(screen.queryByRole('button', { name: 'Desconectar y borrar' })).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Cerrar' })).toBeInTheDocument()
  })

  it('sends no disconnect when the second check fails', async () => {
    const user = userEvent.setup()
    mockedGetGmailConnection.mockResolvedValueOnce(connected).mockRejectedValueOnce(new Error('network'))
    const { onConfirm } = renderDialog()

    await user.click(await screen.findByRole('button', { name: 'Desconectar y borrar' }))

    expect(await screen.findByText('No se pudo comprobar el estado de la conexión. No se ha desconectado nada.')).toBeInTheDocument()
    expect(onConfirm).not.toHaveBeenCalled()
  })

  it('closes with «Cancelar» and with Escape without confirming', async () => {
    const user = userEvent.setup()
    const { onClose, onConfirm } = renderDialog()
    await screen.findByRole('button', { name: 'Desconectar y borrar' })

    await user.click(screen.getByRole('button', { name: 'Cancelar' }))
    screen.getByRole('button', { name: 'Desconectar y borrar' }).focus()
    await user.keyboard('{Escape}')

    expect(onClose).toHaveBeenCalledTimes(2)
    expect(onConfirm).not.toHaveBeenCalled()
  })

  it('ignores Escape and disables the buttons while disconnecting', async () => {
    const user = userEvent.setup()
    const { onClose, onConfirm } = renderDialog()
    onConfirm.mockReturnValue(new Promise(() => {}))

    await user.click(await screen.findByRole('button', { name: 'Desconectar y borrar' }))
    await waitFor(() => expect(onConfirm).toHaveBeenCalled())
    await user.keyboard('{Escape}')

    expect(screen.getByRole('button', { name: 'Desconectando…' })).toBeDisabled()
    expect(screen.getByRole('button', { name: 'Cancelar' })).toBeDisabled()
    expect(onClose).not.toHaveBeenCalled()
  })

  it('keeps the focus inside the dialog', async () => {
    const user = userEvent.setup()
    renderDialog()
    const confirm = await screen.findByRole('button', { name: 'Desconectar y borrar' })
    const cancel = screen.getByRole('button', { name: 'Cancelar' })

    confirm.focus()
    await user.tab()
    expect(cancel).toHaveFocus()

    await user.tab({ shift: true })
    expect(confirm).toHaveFocus()
  })
})
