import { beforeEach, describe, expect, it, vi } from 'vitest'
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { App } from '@/app/App'
import { getCurrentUser, login } from '@/features/auth/api/auth.api'
import { getJobOpportunities } from '@/features/job-opportunities/api/job-opportunities.api'
import { getGmailConnection } from '@/features/gmail/gmail.api'
import { es } from '@/i18n/es'
import { ApiError } from '@/lib/api-error'
import { pageOf } from '@/test/job-opportunity.fixtures'

vi.mock('@/features/auth/api/auth.api', () => ({
  getCurrentUser: vi.fn(),
  login: vi.fn(),
  logout: vi.fn(),
  register: vi.fn(),
}))

vi.mock('@/features/gmail/gmail.api', () => ({
  disconnectGmail: vi.fn(),
  getGmailConnection: vi.fn(),
  getGmailSyncStatus: vi.fn(),
  syncGmail: vi.fn(),
}))

vi.mock('@/features/job-opportunities/api/job-opportunities.api', () => ({
  createJobOpportunity: vi.fn(),
  getJobOpportunities: vi.fn(),
}))

const getCurrentUserMock = vi.mocked(getCurrentUser)
const loginMock = vi.mocked(login)
const getOpportunitiesMock = vi.mocked(getJobOpportunities)
const getGmailConnectionMock = vi.mocked(getGmailConnection)
const authenticatedUser = {
  id: '18a29b6b-92ce-4260-8c3d-b8cc54d7c6de',
  email: 'user@example.test',
  displayName: 'Synthetic User',
}

describe('App authentication flow', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    getCurrentUserMock.mockRejectedValue(new ApiError('Unauthorized', 401))
    loginMock.mockResolvedValue(authenticatedUser)
    getOpportunitiesMock.mockResolvedValue(pageOf([]))
    getGmailConnectionMock.mockResolvedValue(null)
  })

  it("requires login before showing the user's opportunities", async () => {
    const user = userEvent.setup()
    render(<App />)

    await user.type(await screen.findByLabelText(es.auth.email), 'user@example.test')
    await user.type(screen.getByLabelText(es.auth.password), 'synthetic-password')
    await user.click(screen.getByRole('button', { name: es.auth.loginAction }))

    expect(await screen.findByRole('link', { name: 'Ir al dashboard' }))
      .toHaveAttribute('href', '/dashboard')
    expect(screen.queryByRole('link', { name: 'Dashboard' })).not.toBeInTheDocument()
    expect(screen.queryByRole('link', { name: 'Nueva oportunidad' })).not.toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: /Menú de usuario/ }))
    expect(screen.getByRole('button', { name: es.auth.logout })).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: 'Carrera' }))
    expect(screen.getByRole('link', { name: 'Contactos' })).toHaveAttribute('href', '/crm')
    await user.click(screen.getByRole('link', { name: 'Oportunidades' }))

    expect(await screen.findByRole('heading', { name: es.list.title })).toBeInTheDocument()
    expect(loginMock).toHaveBeenCalledWith('user@example.test', 'synthetic-password')
    expect(getOpportunitiesMock).toHaveBeenCalled()
  }, 15_000)

  it('opens the Gmail panel from the «Correo» navigation entry (Day 17 phase 3)', async () => {
    const user = userEvent.setup()
    getCurrentUserMock.mockResolvedValue(authenticatedUser)
    render(<App />)

    const mailLink = await screen.findByRole('link', { name: 'Correo' })
    expect(mailLink).toHaveAttribute('href', '/correo')
    await user.click(mailLink)

    expect(await screen.findByRole('heading', { level: 1, name: 'Correo' })).toBeInTheDocument()
    expect(await screen.findByText('No hay ninguna cuenta de Google conectada.')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Conectar Google' })).toHaveAttribute('href', '/api/gmail/oauth/start')
    expect(window.location.pathname).toBe('/correo')
  })
})
