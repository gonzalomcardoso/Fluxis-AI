import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '@/lib/api-error'
import { GmailSyncSection } from './GmailSyncSection'
import { useGmailSyncStatus, useSyncGmail } from './gmail.queries'
import { gmailSyncResultSchema, gmailSyncStatusSchema, type GmailSyncResult, type GmailSyncStatus } from './gmail.types'

vi.mock('./gmail.queries', () => ({
  useGmailSyncStatus: vi.fn(),
  useSyncGmail: vi.fn(),
}))

const mockedUseGmailSyncStatus = vi.mocked(useGmailSyncStatus)
const mockedUseSyncGmail = vi.mocked(useSyncGmail)

const status: GmailSyncStatus = {
  status: 'SUCCEEDED',
  lastMode: 'FULL',
  lastSuccessAt: '2026-12-14T10:00:00Z',
  finishedAt: '2026-12-14T10:00:00Z',
  lastProcessed: 200,
  lastInserted: 200,
  lastDuplicates: 0,
  lastLimitReached: true,
  lastErrorCode: null,
  storedMessages: 200,
  maxMessagesPerRun: 200,
  retentionDays: 90,
}

function result(overrides: Partial<GmailSyncResult>): GmailSyncResult {
  return {
    status: 'SUCCEEDED',
    mode: 'FULL',
    processed: 3,
    inserted: 3,
    duplicates: 0,
    deleted: 0,
    expired: 0,
    skipped: 0,
    errors: 0,
    limitReached: false,
    errorCode: null,
    storedMessages: 3,
    finishedAt: '2026-12-14T10:00:00Z',
    ...overrides,
  }
}

function mockSync(mutateAsync: () => Promise<GmailSyncResult>) {
  mockedUseSyncGmail.mockReturnValue({ isPending: false, mutateAsync: vi.fn(mutateAsync) } as never)
}

describe('GmailSyncSection', () => {
  beforeEach(() => {
    mockedUseGmailSyncStatus.mockReturnValue({ isError: false, data: status } as never)
    mockSync(() => Promise.resolve(result({})))
  })

  it('shows the stored count, the last success and the approved limits', () => {
    render(<GmailSyncSection canSync />)

    expect(screen.getByText('Mensajes guardados').nextSibling).toHaveTextContent('200')
    expect(screen.getByText(/últimos 90 días, hasta 200 mensajes por sincronización/)).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Sincronizar ahora' })).toBeEnabled()
  })

  it('hides the sync button when the account needs reauthorization', () => {
    render(<GmailSyncSection canSync={false} />)

    expect(screen.queryByRole('button', { name: 'Sincronizar ahora' })).not.toBeInTheDocument()
    expect(screen.getByText('Mensajes guardados')).toBeInTheDocument()
  })

  it('says how many messages were imported and that older ones are not imported', async () => {
    mockSync(() => Promise.resolve(result({ processed: 200, inserted: 200, limitReached: true })))
    render(<GmailSyncSection canSync />)

    await userEvent.click(screen.getByRole('button', { name: 'Sincronizar ahora' }))

    expect(await screen.findByText(
      'Sincronización completada: 200 mensajes nuevos. Se han importado los 200 mensajes más recientes; los anteriores no se importan.',
    )).toBeInTheDocument()
  })

  it('explains a failed run by its stable code', async () => {
    mockSync(() => Promise.resolve(result({ status: 'FAILED', errorCode: 'REAUTH_REQUIRED' })))
    render(<GmailSyncSection canSync />)

    await userEvent.click(screen.getByRole('button', { name: 'Sincronizar ahora' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('Reautoriza Google para volver a sincronizar.')
  })

  it('tells the panel when the user starts a sync, before the request ends', async () => {
    const onSyncStart = vi.fn()
    let finish: (value: GmailSyncResult) => void = () => undefined
    mockSync(() => new Promise<GmailSyncResult>((resolve) => { finish = resolve }))
    render(<GmailSyncSection canSync onSyncStart={onSyncStart} />)

    await userEvent.click(screen.getByRole('button', { name: 'Sincronizar ahora' }))

    expect(onSyncStart).toHaveBeenCalledTimes(1)
    finish(result({}))
    expect(await screen.findByText(/Sincronización completada/)).toBeInTheDocument()
  })

  it('shows the backend message when a sync is already running', async () => {
    mockSync(() => Promise.reject(new ApiError('Ya hay una sincronización en curso.', 409)))
    render(<GmailSyncSection canSync />)

    await userEvent.click(screen.getByRole('button', { name: 'Sincronizar ahora' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('Ya hay una sincronización en curso.')
  })

  it('accepts only counts from the sync API', () => {
    expect(gmailSyncResultSchema.safeParse(result({})).success).toBe(true)
    expect(gmailSyncResultSchema.safeParse({ ...result({}), inserted: -1 }).success).toBe(false)
    expect(gmailSyncStatusSchema.safeParse({ ...status, status: 'UNKNOWN' }).success).toBe(false)
  })
})
