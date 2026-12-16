import { apiRequest } from '@/lib/api-client'
import {
  gmailConnectionStatusSchema,
  gmailDisconnectResultSchema,
  gmailSyncResultSchema,
  gmailSyncStatusSchema,
  type GmailConnectionStatus,
  type GmailDisconnectResult,
  type GmailSyncResult,
  type GmailSyncStatus,
} from './gmail.types'

export async function getGmailConnection(): Promise<GmailConnectionStatus | null> {
  const payload = await apiRequest('/gmail/connection/status')
  if (payload === null) return null
  return gmailConnectionStatusSchema.parse(payload)
}

export async function disconnectGmail(): Promise<GmailDisconnectResult> {
  return apiRequest('/gmail/connection', { method: 'DELETE' }, gmailDisconnectResultSchema)
}

export async function getGmailSyncStatus(): Promise<GmailSyncStatus | null> {
  const payload = await apiRequest('/gmail/sync/status')
  if (payload === null) return null
  return gmailSyncStatusSchema.parse(payload)
}

export async function syncGmail(): Promise<GmailSyncResult> {
  return apiRequest('/gmail/sync', { method: 'POST' }, gmailSyncResultSchema)
}
