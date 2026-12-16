import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes, useLocation, useNavigate, useNavigationType } from 'react-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { GmailConnectionPanel } from './GmailConnectionPanel'
import { getGmailConnection } from './gmail.api'
import { useDisconnectGmail, useGmailConnection, useStoreGmailConnection } from './gmail.queries'
import {
  gmailConnectionStatusSchema,
  gmailDisconnectResultSchema,
  type GmailConnectionStatus,
  type GmailDisconnectResult,
} from './gmail.types'

vi.mock('./gmail.queries', () => ({
  useDisconnectGmail: vi.fn(),
  useGmailConnection: vi.fn(),
  useStoreGmailConnection: vi.fn(),
}))

// The disconnect dialog reads the status on its own (GmailDisconnectDialog.test.tsx has its tests).
vi.mock('./gmail.api', () => ({
  getGmailConnection: vi.fn(),
}))

// The sync section has its own tests (GmailSyncSection.test.tsx).
vi.mock('./GmailSyncSection', () => ({
  GmailSyncSection: ({ canSync, onSyncStart }: { canSync: boolean; onSyncStart?: () => void }) => (
    <div data-testid="gmail-sync-section" data-can-sync={String(canSync)}>
      <button type="button" onClick={() => onSyncStart?.()}>Simular sincronización</button>
    </div>
  ),
}))

vi.mock('@/lib/api-client', () => ({
  apiUrl: (path: string) => `/api${path}`,
}))

const mockedUseGmailConnection = vi.mocked(useGmailConnection)
const mockedUseDisconnectGmail = vi.mocked(useDisconnectGmail)
const mockedUseStoreGmailConnection = vi.mocked(useStoreGmailConnection)
const mockedGetGmailConnection = vi.mocked(getGmailConnection)
const storeConnection = vi.fn()

function connection(status: 'CONNECTED' | 'REAUTH_REQUIRED' | 'REVOKED'): GmailConnectionStatus {
  const base = { id: '00000000-0000-4000-8000-000000000001', provider: 'GOOGLE' as const, connectedAt: '2026-11-28T12:00:00Z' }
  if (status === 'CONNECTED') {
    return { ...base, status, providerAccountId: 'google-sub-123', accountEmail: 'person@example.test', grantedScopes: ['openid'], tokenExpiresAt: null }
  }
  if (status === 'REAUTH_REQUIRED') {
    return { ...base, status, providerAccountId: null, accountEmail: 'person@example.test', grantedScopes: null, tokenExpiresAt: null }
  }
  return { ...base, status, providerAccountId: null, accountEmail: null, grantedScopes: null, tokenExpiresAt: null }
}

function LocationProbe() {
  const location = useLocation()
  const navigationType = useNavigationType()
  return (
    <>
      <span data-testid="location">{location.pathname + location.search}</span>
      <span data-testid="navigation-type">{navigationType}</span>
    </>
  )
}

function HistoryControls() {
  const navigate = useNavigate()
  return (
    <>
      <button type="button" onClick={() => void navigate(-1)}>Atrás</button>
      <button type="button" onClick={() => void navigate(1)}>Adelante</button>
    </>
  )
}

// Opens the confirmation dialog and confirms once the status check shows the account.
async function confirmDisconnect() {
  await userEvent.click(screen.getByRole('button', { name: 'Desconectar' }))
  await userEvent.click(await screen.findByRole('button', { name: 'Desconectar y borrar' }))
}

describe('GmailConnectionPanel', () => {
  beforeEach(() => {
    mockedUseDisconnectGmail.mockReturnValue({
      isPending: false,
      mutateAsync: vi.fn(),
    } as never)
    mockedUseStoreGmailConnection.mockReturnValue(storeConnection)
    mockedGetGmailConnection.mockResolvedValue(connection('CONNECTED'))
  })

  it('does not show the connected callback message after the account is revoked', () => {
    mockedUseGmailConnection.mockReturnValue({
      isPending: false,
      isError: false,
      data: connection('REVOKED'),
    } as never)

    render(
      <MemoryRouter initialEntries={['/dashboard?gmail=connected']}>
        <GmailConnectionPanel />
      </MemoryRouter>,
    )

    expect(screen.queryByText('La cuenta de Google se ha conectado.')).not.toBeInTheDocument()
    expect(screen.getByText('Revocada')).toBeInTheDocument()
  })

  it('shows the connected callback message only for a connected account', () => {
    mockedUseGmailConnection.mockReturnValue({
      isPending: false,
      isError: false,
      data: connection('CONNECTED'),
    } as never)

    render(
      <MemoryRouter initialEntries={['/dashboard?gmail=connected']}>
        <GmailConnectionPanel />
      </MemoryRouter>,
    )

    expect(screen.getByText('La cuenta de Google se ha conectado.')).toBeInTheDocument()
  })

  async function disconnectWith(result: GmailDisconnectResult) {
    mockedUseGmailConnection.mockReturnValue({
      isPending: false,
      isError: false,
      data: connection('CONNECTED'),
    } as never)
    const mutateAsync = vi.fn().mockResolvedValue(result)
    mockedUseDisconnectGmail.mockReturnValue({ isPending: false, mutateAsync } as never)

    render(
      <MemoryRouter initialEntries={['/dashboard']}>
        <GmailConnectionPanel />
      </MemoryRouter>,
    )
    await confirmDisconnect()
    expect(mutateAsync).toHaveBeenCalledTimes(1)
  }

  it('shows the confirmed revocation result without asking for manual revocation', async () => {
    await disconnectWith('REMOTE_REVOCATION_CONFIRMED')

    expect(await screen.findByText('Gmail desconectado. Google ha confirmado la revocación del acceso.')).toBeInTheDocument()
    expect(screen.queryByText(/Revoca el acceso manualmente/)).not.toBeInTheDocument()
  })

  it.each([
    ['REMOTE_REVOCATION_UNCONFIRMED', 'Google no confirmó la revocación del acceso'],
    ['CREDENTIAL_READ_ERROR', 'no se pudieron leer las credenciales'],
  ] as const)('asks for manual revocation in Google when the result is %s', async (result, text) => {
    await disconnectWith(result)

    const alert = await screen.findByRole('alert')
    expect(alert).toHaveTextContent(text)
    expect(alert).toHaveTextContent('Revoca el acceso manualmente')
    const link = screen.getByRole('link', { name: /tu cuenta de Google/ })
    expect(link).toHaveAttribute('href', 'https://myaccount.google.com/permissions')
    expect(link).toHaveAttribute('rel', 'noreferrer')
  })

  it('keeps no Google credentials in the browser storage after disconnecting', async () => {
    await disconnectWith('REMOTE_REVOCATION_UNCONFIRMED')

    expect(window.localStorage.length).toBe(0)
    expect(window.sessionStorage.length).toBe(0)
  })

  it('removes the callback result from the URL but keeps its message', async () => {
    mockedUseGmailConnection.mockReturnValue({
      isPending: false,
      isError: false,
      data: connection('CONNECTED'),
    } as never)

    render(
      <MemoryRouter initialEntries={['/dashboard?gmail=error&tab=main']}>
        <GmailConnectionPanel />
        <LocationProbe />
      </MemoryRouter>,
    )

    expect(screen.getByText('No se pudo completar la autorización de Google.')).toBeInTheDocument()
    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent(/^\/dashboard\?tab=main$/))
  })

  it('hides an earlier callback error once the account is disconnected', async () => {
    mockedUseGmailConnection.mockReturnValue({
      isPending: false,
      isError: false,
      data: connection('CONNECTED'),
    } as never)
    const mutateAsync = vi.fn().mockResolvedValue('REMOTE_REVOCATION_CONFIRMED')
    mockedUseDisconnectGmail.mockReturnValue({ isPending: false, mutateAsync } as never)

    render(
      <MemoryRouter initialEntries={['/dashboard?gmail=error']}>
        <GmailConnectionPanel />
      </MemoryRouter>,
    )
    expect(screen.getByText('No se pudo completar la autorización de Google.')).toBeInTheDocument()

    await confirmDisconnect()

    expect(await screen.findByText('Gmail desconectado. Google ha confirmado la revocación del acceso.')).toBeInTheDocument()
    expect(screen.queryByText('No se pudo completar la autorización de Google.')).not.toBeInTheDocument()
  })

  describe('OAuth callback message lifetime (Day 17 phase 3, decision 11 C)', () => {
    const callbackError = 'No se pudo completar la autorización de Google.'

    function mockConnection(data: GmailConnectionStatus) {
      mockedUseGmailConnection.mockReturnValue({ isPending: false, isError: false, data } as never)
    }

    function renderCallback(entry: string) {
      return render(
        <MemoryRouter initialEntries={[entry]}>
          <GmailConnectionPanel />
        </MemoryRouter>,
      )
    }

    it('keeps the callback error while the connection state does not change', async () => {
      mockConnection(connection('CONNECTED'))
      const view = renderCallback('/correo?gmail=error')
      expect(screen.getByText(callbackError)).toBeInTheDocument()

      // A refetch with the same state (for example after the URL cleanup) keeps it.
      mockConnection({ ...connection('CONNECTED') })
      view.rerender(<MemoryRouter initialEntries={['/correo?gmail=error']}><GmailConnectionPanel /></MemoryRouter>)

      expect(screen.getByText(callbackError)).toBeInTheDocument()
    })

    it('hides the callback error when the status changes (CONNECTED to REAUTH_REQUIRED)', () => {
      mockConnection(connection('CONNECTED'))
      const view = renderCallback('/correo?gmail=error')
      expect(screen.getByText(callbackError)).toBeInTheDocument()

      mockConnection(connection('REAUTH_REQUIRED'))
      view.rerender(<MemoryRouter initialEntries={['/correo?gmail=error']}><GmailConnectionPanel /></MemoryRouter>)

      expect(screen.queryByText(callbackError)).not.toBeInTheDocument()
      expect(screen.getByText('Reautorización necesaria')).toBeInTheDocument()
    })

    it('hides the callback error when the connection is replaced (new connectedAt)', () => {
      mockConnection(connection('CONNECTED'))
      const view = renderCallback('/correo?gmail=error')

      mockConnection({ ...connection('CONNECTED'), connectedAt: '2026-12-16T16:42:27Z' })
      view.rerender(<MemoryRouter initialEntries={['/correo?gmail=error']}><GmailConnectionPanel /></MemoryRouter>)

      expect(screen.queryByText(callbackError)).not.toBeInTheDocument()
    })

    it('hides the conflict message when the status changes (REVOKED to CONNECTED)', () => {
      mockConnection(connection('REVOKED'))
      const view = renderCallback('/correo?gmail=conflict')
      expect(screen.getByText('La cuenta de Google no coincide con la identidad conectada.')).toBeInTheDocument()

      mockConnection(connection('CONNECTED'))
      view.rerender(<MemoryRouter initialEntries={['/correo?gmail=conflict']}><GmailConnectionPanel /></MemoryRouter>)

      expect(screen.queryByText('La cuenta de Google no coincide con la identidad conectada.')).not.toBeInTheDocument()
    })

    it('records the state once loaded, so a callback that arrives while loading is still shown', () => {
      mockedUseGmailConnection.mockReturnValue({ isPending: true, isError: false, data: undefined } as never)
      const view = renderCallback('/correo?gmail=error')

      mockConnection(connection('CONNECTED'))
      view.rerender(<MemoryRouter initialEntries={['/correo?gmail=error']}><GmailConnectionPanel /></MemoryRouter>)

      expect(screen.getByText(callbackError)).toBeInTheDocument()
    })

    it('hides the callback error when the user starts a sync', async () => {
      mockConnection(connection('CONNECTED'))
      renderCallback('/correo?gmail=error')

      await userEvent.click(screen.getByRole('button', { name: 'Simular sincronización' }))

      expect(screen.queryByText(callbackError)).not.toBeInTheDocument()
    })

    it('hides the callback error when the user opens the disconnect dialog, also after cancelling', async () => {
      mockConnection(connection('CONNECTED'))
      renderCallback('/correo?gmail=error')

      await userEvent.click(screen.getByRole('button', { name: 'Desconectar' }))
      await userEvent.click(await screen.findByRole('button', { name: 'Cancelar' }))

      expect(screen.queryByText(callbackError)).not.toBeInTheDocument()
      expect(screen.getByText('Conectada')).toBeInTheDocument()
    })

    it('still shows a disconnect error that happens after the callback message was hidden', async () => {
      mockConnection(connection('CONNECTED'))
      mockedUseDisconnectGmail.mockReturnValue({ isPending: false, mutateAsync: vi.fn().mockRejectedValue(new Error('boom')) } as never)
      renderCallback('/correo?gmail=error')

      await confirmDisconnect()

      expect(await screen.findByText('No se pudo completar la desconexión local.')).toBeInTheDocument()
      expect(screen.queryByText(callbackError)).not.toBeInTheDocument()
    })
  })

  describe('OAuth callback without the Gmail permission (Day 17, P22)', () => {
    const missingScopes = 'Google no concedió el permiso de Gmail. Vuelve a conectar y marca la casilla de acceso a Gmail.'
    const genericError = 'No se pudo completar la autorización de Google.'

    function mockConnection(data: GmailConnectionStatus) {
      mockedUseGmailConnection.mockReturnValue({ isPending: false, isError: false, data } as never)
    }

    function renderCallback(entry: string) {
      return render(
        <MemoryRouter initialEntries={[entry]}>
          <GmailConnectionPanel />
          <LocationProbe />
        </MemoryRouter>,
      )
    }

    it.each([
      ['REVOKED', 'Revocada', 'Conectar Google'],
      ['REAUTH_REQUIRED', 'Reautorización necesaria', 'Reautorizar Google'],
    ] as const)('shows the specific error from %s, cleans the URL and keeps the status', async (status, label, action) => {
      mockConnection(connection(status))
      renderCallback('/correo?gmail=missing_scopes&tab=main')

      expect(screen.getByRole('alert')).toHaveTextContent(missingScopes)
      expect(screen.queryByText(genericError)).not.toBeInTheDocument()
      expect(screen.getByText(label)).toBeInTheDocument()
      expect(screen.getByRole('link', { name: action })).toHaveAttribute('href', '/api/gmail/oauth/start')
      await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent(/^\/correo\?tab=main$/))
      expect(screen.getByTestId('navigation-type')).toHaveTextContent('REPLACE')
    })

    it('hides the message when the connection state changes (REVOKED to CONNECTED)', () => {
      mockConnection(connection('REVOKED'))
      const view = renderCallback('/correo?gmail=missing_scopes')
      expect(screen.getByText(missingScopes)).toBeInTheDocument()

      mockConnection(connection('CONNECTED'))
      view.rerender(<MemoryRouter initialEntries={['/correo?gmail=missing_scopes']}><GmailConnectionPanel /></MemoryRouter>)

      expect(screen.queryByText(missingScopes)).not.toBeInTheDocument()
    })

    it('hides the message when the user starts a sync', async () => {
      mockConnection(connection('REAUTH_REQUIRED'))
      renderCallback('/correo?gmail=missing_scopes')
      expect(screen.getByText(missingScopes)).toBeInTheDocument()

      await userEvent.click(screen.getByRole('button', { name: 'Simular sincronización' }))

      expect(screen.queryByText(missingScopes)).not.toBeInTheDocument()
    })

    it('hides the message when the user opens the disconnect dialog, also after cancelling', async () => {
      mockConnection(connection('REAUTH_REQUIRED'))
      mockedGetGmailConnection.mockResolvedValue(connection('REAUTH_REQUIRED'))
      renderCallback('/correo?gmail=missing_scopes')
      expect(screen.getByText(missingScopes)).toBeInTheDocument()

      await userEvent.click(screen.getByRole('button', { name: 'Desconectar' }))
      await userEvent.click(await screen.findByRole('button', { name: 'Cancelar' }))

      expect(screen.queryByText(missingScopes)).not.toBeInTheDocument()
      expect(screen.getByText('Reautorización necesaria')).toBeInTheDocument()
    })

    it('keeps the generic error for gmail=error', () => {
      mockConnection(connection('REVOKED'))
      renderCallback('/correo?gmail=error')

      expect(screen.getByRole('alert')).toHaveTextContent(genericError)
      expect(screen.queryByText(missingScopes)).not.toBeInTheDocument()
    })

    it('shows nothing for an unknown callback result', () => {
      mockConnection(connection('REVOKED'))
      renderCallback('/correo?gmail=missing_scope')

      expect(screen.queryByRole('alert')).not.toBeInTheDocument()
    })
  })

  function renderWith(status: 'CONNECTED' | 'REAUTH_REQUIRED' | 'REVOKED') {
    mockedUseGmailConnection.mockReturnValue({
      isPending: false,
      isError: false,
      data: connection(status),
    } as never)
    render(
      <MemoryRouter initialEntries={['/dashboard']}>
        <GmailConnectionPanel />
      </MemoryRouter>,
    )
  }

  it('shows the state, the account and the disconnect action for a connected account', () => {
    renderWith('CONNECTED')

    expect(screen.getByText('Conectada')).toBeInTheDocument()
    expect(screen.getByText('person@example.test')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Desconectar' })).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /Google$/ })).not.toBeInTheDocument()
  })

  it('keeps the account email when reauthorization is required and offers both actions', () => {
    renderWith('REAUTH_REQUIRED')

    expect(screen.getByText('Reautorización necesaria')).toBeInTheDocument()
    expect(screen.getByText('Cuenta')).toBeInTheDocument()
    expect(screen.getByText('person@example.test')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Reautorizar Google' })).toHaveAttribute('href', '/api/gmail/oauth/start')
    // Day 17 phase 3, decision 1 = B: REAUTH_REQUIRED can be disconnected without authorizing again.
    expect(screen.getByRole('button', { name: 'Desconectar' })).toBeInTheDocument()
  })

  it('shows no account data for a revoked connection and offers a new connection', () => {
    renderWith('REVOKED')

    expect(screen.getByText('Revocada')).toBeInTheDocument()
    expect(screen.queryByText('Cuenta')).not.toBeInTheDocument()
    expect(screen.queryByText(/@/)).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Conectar Google' })).toHaveAttribute('href', '/api/gmail/oauth/start')
    expect(screen.queryByRole('button', { name: 'Desconectar' })).not.toBeInTheDocument()
  })

  it.each(['CONNECTED', 'REAUTH_REQUIRED', 'REVOKED'] as const)('accepts the reduced %s response', (status) => {
    expect(gmailConnectionStatusSchema.safeParse(connection(status)).success).toBe(true)
  })

  it.each([
    ['providerAccountId', 'google-sub-123'],
    ['accountEmail', 'person@example.test'],
    ['grantedScopes', ['openid']],
    ['tokenExpiresAt', '2026-11-28T13:00:00Z'],
  ] as const)('rejects a REVOKED response that still exposes %s', (field, value) => {
    expect(gmailConnectionStatusSchema.safeParse({ ...connection('REVOKED'), [field]: value }).success).toBe(false)
  })

  it.each([
    ['providerAccountId', 'google-sub-123'],
    ['grantedScopes', ['openid']],
  ] as const)('rejects a REAUTH_REQUIRED response that still exposes %s', (field, value) => {
    expect(gmailConnectionStatusSchema.safeParse({ ...connection('REAUTH_REQUIRED'), [field]: value }).success).toBe(false)
  })

  it('rejects a REAUTH_REQUIRED response without the account email', () => {
    expect(gmailConnectionStatusSchema.safeParse({ ...connection('REAUTH_REQUIRED'), accountEmail: null }).success).toBe(false)
  })

  it('rejects an unknown connection status', () => {
    expect(gmailConnectionStatusSchema.safeParse({ ...connection('CONNECTED'), status: 'DELETED' }).success).toBe(false)
  })

  it.each([
    ['CONNECTED', 'true'],
    ['REAUTH_REQUIRED', 'false'],
  ] as const)('shows the sync section for a %s account (can sync: %s)', (status, canSync) => {
    mockedUseGmailConnection.mockReturnValue({ isPending: false, isError: false, data: connection(status) } as never)

    render(<MemoryRouter><GmailConnectionPanel /></MemoryRouter>)

    expect(screen.getByTestId('gmail-sync-section')).toHaveAttribute('data-can-sync', canSync)
  })

  it('hides the sync section after the account is revoked', () => {
    mockedUseGmailConnection.mockReturnValue({ isPending: false, isError: false, data: connection('REVOKED') } as never)

    render(<MemoryRouter><GmailConnectionPanel /></MemoryRouter>)

    expect(screen.queryByTestId('gmail-sync-section')).not.toBeInTheDocument()
  })

  it('rejects unknown disconnect results from the API', () => {
    expect(gmailDisconnectResultSchema.safeParse('DELETED_EVERYTHING').success).toBe(false)
    expect(gmailDisconnectResultSchema.safeParse('TOKEN_ALREADY_REVOKED').success).toBe(true)
  })

  describe('disconnect confirmation (Day 17 phase 3)', () => {
    function renderConnected(status: 'CONNECTED' | 'REAUTH_REQUIRED' = 'CONNECTED') {
      mockedUseGmailConnection.mockReturnValue({ isPending: false, isError: false, data: connection(status) } as never)
      const mutateAsync = vi.fn().mockResolvedValue('REMOTE_REVOCATION_CONFIRMED')
      mockedUseDisconnectGmail.mockReturnValue({ isPending: false, mutateAsync } as never)
      render(<MemoryRouter initialEntries={['/correo']}><GmailConnectionPanel /></MemoryRouter>)
      return mutateAsync
    }

    it('does not disconnect when the button is clicked: it opens the dialog', async () => {
      const mutateAsync = renderConnected()

      await userEvent.click(screen.getByRole('button', { name: 'Desconectar' }))

      expect(await screen.findByRole('alertdialog')).toBeInTheDocument()
      expect(await screen.findByRole('button', { name: 'Desconectar y borrar' })).toBeInTheDocument()
      expect(mutateAsync).not.toHaveBeenCalled()
      expect(mockedGetGmailConnection).toHaveBeenCalledTimes(1)
    })

    it('cancels without any change and gives the focus back to «Desconectar»', async () => {
      const mutateAsync = renderConnected()
      await userEvent.click(screen.getByRole('button', { name: 'Desconectar' }))
      await screen.findByRole('button', { name: 'Desconectar y borrar' })

      await userEvent.click(screen.getByRole('button', { name: 'Cancelar' }))

      expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument()
      expect(mutateAsync).not.toHaveBeenCalled()
      expect(screen.getByRole('button', { name: 'Desconectar' })).toHaveFocus()
      expect(screen.getByText('Conectada')).toBeInTheDocument()
    })

    it('checks the status again every time the dialog opens', async () => {
      renderConnected()

      await userEvent.click(screen.getByRole('button', { name: 'Desconectar' }))
      await screen.findByRole('button', { name: 'Desconectar y borrar' })
      await userEvent.keyboard('{Escape}')
      await userEvent.click(screen.getByRole('button', { name: 'Desconectar' }))
      await screen.findByRole('button', { name: 'Desconectar y borrar' })

      expect(mockedGetGmailConnection).toHaveBeenCalledTimes(2)
    })

    it('in a stale tab, stores the revoked status, shows why and sends no disconnect', async () => {
      const mutateAsync = renderConnected()
      mockedGetGmailConnection.mockResolvedValue(connection('REVOKED'))

      await userEvent.click(screen.getByRole('button', { name: 'Desconectar' }))

      expect(await screen.findByText(/Esta cuenta ya estaba desconectada/)).toBeInTheDocument()
      expect(screen.queryByRole('button', { name: 'Desconectar y borrar' })).not.toBeInTheDocument()
      expect(storeConnection).toHaveBeenCalledWith(connection('REVOKED'))
      expect(mutateAsync).not.toHaveBeenCalled()
    })

    it('keeps the panel when the status check fails', async () => {
      const mutateAsync = renderConnected()
      mockedGetGmailConnection.mockRejectedValue(new Error('network'))

      await userEvent.click(screen.getByRole('button', { name: 'Desconectar' }))

      expect(await screen.findByText(/No se pudo comprobar el estado de la conexión/)).toBeInTheDocument()
      expect(screen.getByText('Conectada')).toBeInTheDocument()
      expect(screen.queryByText('No se pudo consultar la conexión de Gmail.')).not.toBeInTheDocument()
      expect(storeConnection).not.toHaveBeenCalled()
      expect(mutateAsync).not.toHaveBeenCalled()
    })

    it('sends no disconnect when the status changed between opening and confirming', async () => {
      const mutateAsync = renderConnected()
      mockedGetGmailConnection
        .mockResolvedValueOnce(connection('CONNECTED'))
        .mockResolvedValueOnce(connection('REVOKED'))

      await confirmDisconnect()

      expect(await screen.findByText(/La conexión ha cambiado/)).toBeInTheDocument()
      expect(mutateAsync).not.toHaveBeenCalled()
    })

    it('disconnects a REAUTH_REQUIRED account and separates the local deletion from the Google revocation', async () => {
      const mutateAsync = renderConnected('REAUTH_REQUIRED')
      mutateAsync.mockResolvedValue('CREDENTIALS_ABSENT')
      mockedGetGmailConnection.mockResolvedValue(connection('REAUTH_REQUIRED'))

      await confirmDisconnect()

      expect(mutateAsync).toHaveBeenCalledTimes(1)
      expect(await screen.findByText(/Se han borrado de Fluxis AI los correos sincronizados/)).toBeInTheDocument()
      expect(screen.getByText(/Fluxis AI no ha podido pedir a Google que revoque el acceso/)).toBeInTheDocument()
      expect(screen.getByRole('link', { name: /tu cuenta de Google/ })).toHaveAttribute('href', 'https://myaccount.google.com/permissions')
      expect(screen.queryByText('Gmail desconectado. No había credenciales activas que revocar en Google.')).not.toBeInTheDocument()
      expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument()
    })

    it('keeps the existing message for CREDENTIALS_ABSENT from a CONNECTED account', async () => {
      const mutateAsync = renderConnected()
      mutateAsync.mockResolvedValue('CREDENTIALS_ABSENT')

      await confirmDisconnect()

      expect(await screen.findByText('Gmail desconectado. No había credenciales activas que revocar en Google.')).toBeInTheDocument()
    })

    it('keeps the local error message when the disconnect fails and closes the dialog', async () => {
      const mutateAsync = renderConnected()
      mutateAsync.mockRejectedValue(new Error('cleanup failed'))

      await confirmDisconnect()

      expect(await screen.findByText('No se pudo completar la desconexión local.')).toBeInTheDocument()
      expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument()
    })
  })

  describe('OAuth result in the SPA history (Day 17 phase 3, decision 6)', () => {
    function renderCallback(entry: string) {
      mockedUseGmailConnection.mockReturnValue({ isPending: false, isError: false, data: connection('CONNECTED') } as never)
      return render(
        <MemoryRouter initialEntries={['/anterior', entry]} initialIndex={1}>
          <Routes>
            <Route path="/anterior" element={<p>Página anterior</p>} />
            <Route path="/correo" element={<GmailConnectionPanel />} />
          </Routes>
          <LocationProbe />
          <HistoryControls />
        </MemoryRouter>,
      )
    }

    it('replaces the history entry instead of pushing a new one', async () => {
      renderCallback('/correo?gmail=connected&tab=main')

      expect(screen.getByText('La cuenta de Google se ha conectado.')).toBeInTheDocument()
      await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent(/^\/correo\?tab=main$/))
      expect(screen.getByTestId('navigation-type')).toHaveTextContent('REPLACE')
    })

    it('«Atrás» does not bring the callback result back, and «Adelante» shows no OAuth message', async () => {
      renderCallback('/correo?gmail=error&tab=main')
      await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent(/^\/correo\?tab=main$/))

      await userEvent.click(screen.getByRole('button', { name: 'Atrás' }))

      expect(screen.getByTestId('location')).toHaveTextContent(/^\/anterior$/)
      expect(screen.getByText('Página anterior')).toBeInTheDocument()

      await userEvent.click(screen.getByRole('button', { name: 'Adelante' }))

      expect(screen.getByTestId('location')).toHaveTextContent(/^\/correo\?tab=main$/)
      expect(screen.queryByText('No se pudo completar la autorización de Google.')).not.toBeInTheDocument()
    })

    it.each([
      ['conflict', 'La cuenta de Google no coincide con la identidad conectada.'],
      ['error', 'No se pudo completar la autorización de Google.'],
      ['connected', 'La cuenta de Google se ha conectado.'],
      ['missing_scopes', 'Google no concedió el permiso de Gmail. Vuelve a conectar y marca la casilla de acceso a Gmail.'],
    ] as const)('a reload after the cleanup does not show the %s message again', async (result, message) => {
      const first = renderCallback(`/correo?gmail=${result}&tab=main`)
      expect(screen.getByText(message)).toBeInTheDocument()
      await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent(/^\/correo\?tab=main$/))
      const cleaned = screen.getByTestId('location').textContent ?? ''
      first.unmount()

      // A reload starts again from the cleaned URL.
      renderCallback(cleaned)

      expect(screen.queryByText(message)).not.toBeInTheDocument()
      expect(screen.getByTestId('location')).toHaveTextContent(/^\/correo\?tab=main$/)
    })
  })
})
