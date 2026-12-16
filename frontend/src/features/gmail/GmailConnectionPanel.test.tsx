import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, useLocation } from 'react-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { GmailConnectionPanel } from './GmailConnectionPanel'
import { useDisconnectGmail, useGmailConnection } from './gmail.queries'
import {
  gmailConnectionStatusSchema,
  gmailDisconnectResultSchema,
  type GmailConnectionStatus,
  type GmailDisconnectResult,
} from './gmail.types'

vi.mock('./gmail.queries', () => ({
  useDisconnectGmail: vi.fn(),
  useGmailConnection: vi.fn(),
}))

// The sync section has its own tests (GmailSyncSection.test.tsx).
vi.mock('./GmailSyncSection', () => ({
  GmailSyncSection: ({ canSync }: { canSync: boolean }) => <div data-testid="gmail-sync-section" data-can-sync={String(canSync)} />,
}))

vi.mock('@/lib/api-client', () => ({
  apiUrl: (path: string) => `/api${path}`,
}))

const mockedUseGmailConnection = vi.mocked(useGmailConnection)
const mockedUseDisconnectGmail = vi.mocked(useDisconnectGmail)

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
  return <span data-testid="location">{location.pathname + location.search}</span>
}

describe('GmailConnectionPanel', () => {
  beforeEach(() => {
    mockedUseDisconnectGmail.mockReturnValue({
      isPending: false,
      mutateAsync: vi.fn(),
    } as never)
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
    await userEvent.click(screen.getByRole('button', { name: 'Desconectar' }))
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

    await userEvent.click(screen.getByRole('button', { name: 'Desconectar' }))

    expect(await screen.findByText('Gmail desconectado. Google ha confirmado la revocación del acceso.')).toBeInTheDocument()
    expect(screen.queryByText('No se pudo completar la autorización de Google.')).not.toBeInTheDocument()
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

  it('keeps the account email when reauthorization is required', () => {
    renderWith('REAUTH_REQUIRED')

    expect(screen.getByText('Reautorización necesaria')).toBeInTheDocument()
    expect(screen.getByText('Cuenta')).toBeInTheDocument()
    expect(screen.getByText('person@example.test')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Reautorizar Google' })).toHaveAttribute('href', '/api/gmail/oauth/start')
    expect(screen.queryByRole('button', { name: 'Desconectar' })).not.toBeInTheDocument()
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
})
