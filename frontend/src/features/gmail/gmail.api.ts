import { apiRequest } from '@/lib/api-client'
import {
  gmailConnectionStatusSchema,
  gmailDisconnectResultSchema,
  type GmailConnectionStatus,
  type GmailDisconnectResult,
} from './gmail.types'

export async function getGmailConnection(): Promise<GmailConnectionStatus | null> {
  const payload = await apiRequest('/gmail/connection/status')
  if (payload === null) return null
  return gmailConnectionStatusSchema.parse(payload)
}

export async function disconnectGmail(): Promise<GmailDisconnectResult> {
  return apiRequest('/gmail/connection', { method: 'DELETE' }, gmailDisconnectResultSchema)
}
