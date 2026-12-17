import { z } from 'zod'
import { uuidSchema } from '@/lib/uuid.schema'

// Fields every state returns.
const connectionBaseSchema = z.object({
  // ADR-0007: same UUID shape check as the other modules.
  id: uuidSchema,
  provider: z.literal('GOOGLE'),
  connectedAt: z.string(),
})

// The backend reduces the response by state: only CONNECTED exposes the Google identity,
// the scopes and the token expiry; REAUTH_REQUIRED keeps only the email the user must
// authorize again; REVOKED exposes no identity data.
const connectedSchema = connectionBaseSchema.extend({
  status: z.literal('CONNECTED'),
  providerAccountId: z.string(),
  accountEmail: z.string().email(),
  grantedScopes: z.array(z.string()),
  tokenExpiresAt: z.string().nullable(),
})

const reauthRequiredSchema = connectionBaseSchema.extend({
  status: z.literal('REAUTH_REQUIRED'),
  providerAccountId: z.null(),
  accountEmail: z.string().email(),
  grantedScopes: z.null(),
  tokenExpiresAt: z.null(),
})

const revokedSchema = connectionBaseSchema.extend({
  status: z.literal('REVOKED'),
  providerAccountId: z.null(),
  accountEmail: z.null(),
  grantedScopes: z.null(),
  tokenExpiresAt: z.null(),
})

export const gmailConnectionStatusSchema = z.discriminatedUnion('status', [
  connectedSchema,
  reauthRequiredSchema,
  revokedSchema,
])

export type GmailConnectionStatus = z.infer<typeof gmailConnectionStatusSchema>

export const gmailDisconnectResultSchema = z.enum([
  'REMOTE_REVOCATION_CONFIRMED',
  'TOKEN_ALREADY_REVOKED',
  'REMOTE_REVOCATION_UNCONFIRMED',
  'CREDENTIALS_ABSENT',
  'CREDENTIAL_READ_ERROR',
])

export type GmailDisconnectResult = z.infer<typeof gmailDisconnectResultSchema>

// Metadata sync (Day 17). Counts only: the backend never sends message ids, senders or subjects.
export const gmailSyncModeSchema = z.enum(['FULL', 'INCREMENTAL'])

export const gmailSyncResultSchema = z.object({
  status: z.enum(['SUCCEEDED', 'FAILED']),
  mode: gmailSyncModeSchema,
  processed: z.number().int().nonnegative(),
  inserted: z.number().int().nonnegative(),
  duplicates: z.number().int().nonnegative(),
  deleted: z.number().int().nonnegative(),
  expired: z.number().int().nonnegative(),
  skipped: z.number().int().nonnegative(),
  errors: z.number().int().nonnegative(),
  limitReached: z.boolean(),
  errorCode: z.string().nullable(),
  storedMessages: z.number().int().nonnegative(),
  finishedAt: z.string(),
})

export type GmailSyncResult = z.infer<typeof gmailSyncResultSchema>

export const gmailSyncStatusSchema = z.object({
  // null: the current Google identity was never synced.
  status: z.enum(['IDLE', 'RUNNING', 'SUCCEEDED', 'FAILED']).nullable(),
  lastMode: gmailSyncModeSchema.nullable(),
  lastSuccessAt: z.string().nullable(),
  finishedAt: z.string().nullable(),
  lastProcessed: z.number().int().nonnegative(),
  lastInserted: z.number().int().nonnegative(),
  lastDuplicates: z.number().int().nonnegative(),
  lastLimitReached: z.boolean(),
  lastErrorCode: z.string().nullable(),
  storedMessages: z.number().int().nonnegative(),
  maxMessagesPerRun: z.number().int().positive(),
  retentionDays: z.number().int().positive(),
})

export type GmailSyncStatus = z.infer<typeof gmailSyncStatusSchema>
