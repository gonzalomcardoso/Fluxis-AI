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
