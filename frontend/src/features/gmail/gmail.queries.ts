import { useCallback } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { disconnectGmail, getGmailConnection, getGmailSyncStatus, syncGmail } from './gmail.api'
import type { GmailConnectionStatus } from './gmail.types'

export const gmailConnectionQueryKey = ['gmail', 'connection'] as const
export const gmailSyncStatusQueryKey = ['gmail', 'sync-status'] as const

export function useGmailConnection() {
  return useQuery({ queryKey: gmailConnectionQueryKey, queryFn: getGmailConnection })
}

/**
 * Stores a status read outside the shared query (the disconnect dialog checks it on its
 * own, so that a failed check never puts the panel's query in error state). Only
 * successful reads are stored.
 */
export function useStoreGmailConnection() {
  const queryClient = useQueryClient()
  return useCallback((connection: GmailConnectionStatus | null) => {
    queryClient.setQueryData(gmailConnectionQueryKey, connection)
  }, [queryClient])
}

export function useDisconnectGmail() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: disconnectGmail,
    onSuccess: () => Promise.all([
      queryClient.invalidateQueries({ queryKey: gmailConnectionQueryKey }),
      queryClient.invalidateQueries({ queryKey: gmailSyncStatusQueryKey }),
    ]),
  })
}

export function useGmailSyncStatus(enabled: boolean) {
  return useQuery({ queryKey: gmailSyncStatusQueryKey, queryFn: getGmailSyncStatus, enabled })
}

export function useSyncGmail() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: syncGmail,
    // A sync can move the connection to REAUTH_REQUIRED: both views are reloaded.
    onSettled: () => Promise.all([
      queryClient.invalidateQueries({ queryKey: gmailConnectionQueryKey }),
      queryClient.invalidateQueries({ queryKey: gmailSyncStatusQueryKey }),
    ]),
  })
}
