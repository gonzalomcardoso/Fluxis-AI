import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, useLocation } from 'react-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { GmailConnectionPanel } from './GmailConnectionPanel'
import { useDisconnectGmail, useGmailConnection } from './gmail.queries'
import { gmailDisconnectResultSchema, type GmailDisconnectResult } from './gmail.types'

vi.mock('./gmail.queries', () => ({
  useDisconnectGmail: vi.fn(),
  useGmailConnection: vi.fn(),
}))

vi.mock('@/lib/api-client', () => ({
  apiUrl: (path: string) => `/api${path}`,
}))

const mockedUseGmailConnection = vi.mocked(useGmailConnection)
const mockedUseDisconnectGmail = vi.mocked(useDisconnectGmail)

function connection(status: 'CONNECTED' | 'REAUTH_REQUIRED' | 'REVOKED') {
  return {
    id: '00000000-0000-0000-0000-000000000001',
    provider: 'GOOGLE' as const,
    providerAccountId: 'google-sub-123',
    accountEmail: 'person@example.test',
    grantedScopes: ['openid'],
    tokenExpiresAt: null,
    status,
    connectedAt: '2026-11-28T12:00:00Z',
  }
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

  it('rejects unknown disconnect results from the API', () => {
    expect(gmailDisconnectResultSchema.safeParse('DELETED_EVERYTHING').success).toBe(false)
    expect(gmailDisconnectResultSchema.safeParse('TOKEN_ALREADY_REVOKED').success).toBe(true)
  })
})
