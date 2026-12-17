import { z } from 'zod'

export const gmailConnectionStatusSchema = z.object({
  id: z.string().uuid(),
  provider: z.literal('GOOGLE'),
  providerAccountId: z.string(),
  accountEmail: z.string().email(),
  grantedScopes: z.array(z.string()),
  tokenExpiresAt: z.string().nullable(),
  status: z.enum(['CONNECTED', 'REAUTH_REQUIRED', 'REVOKED']),
  connectedAt: z.string(),
})

export type GmailConnectionStatus = z.infer<typeof gmailConnectionStatusSchema>

export const gmailDisconnectResultSchema = z.enum([
  'REMOTE_REVOCATION_CONFIRMED',
  'TOKEN_ALREADY_REVOKED',
  'REMOTE_REVOCATION_UNCONFIRMED',
  'CREDENTIALS_ABSENT',
  'CREDENTIAL_READ_ERROR',
])

export type GmailDisconnectResult = z.infer<typeof gmailDisconnectResultSchema>
