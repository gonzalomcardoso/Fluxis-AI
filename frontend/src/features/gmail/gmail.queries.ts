import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { disconnectGmail, getGmailConnection, getGmailSyncStatus, syncGmail } from './gmail.api'

export const gmailConnectionQueryKey = ['gmail', 'connection'] as const
export const gmailSyncStatusQueryKey = ['gmail', 'sync-status'] as const

export function useGmailConnection() {
  return useQuery({ queryKey: gmailConnectionQueryKey, queryFn: getGmailConnection })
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
