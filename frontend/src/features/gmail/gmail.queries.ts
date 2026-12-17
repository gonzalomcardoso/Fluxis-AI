import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { disconnectGmail, getGmailConnection } from './gmail.api'

export const gmailConnectionQueryKey = ['gmail', 'connection'] as const

export function useGmailConnection() {
  return useQuery({ queryKey: gmailConnectionQueryKey, queryFn: getGmailConnection })
}

export function useDisconnectGmail() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: disconnectGmail,
    onSuccess: () => queryClient.invalidateQueries({ queryKey: gmailConnectionQueryKey }),
  })
}
