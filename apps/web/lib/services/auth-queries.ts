"use client"

import { useMutation, useQueryClient } from "@tanstack/react-query"
import type { CredentialAction, LoginCredentials } from "@/lib/domain/auth"
import { currentUserQueryKey } from "@/lib/services/current-user"
import { serviceRegistry } from "@/lib/services/registry"

export function useLogin() {
  const queryClient = useQueryClient()

  return useMutation({
    mutationFn: (credentials: LoginCredentials) =>
      serviceRegistry.currentUser.login(credentials),
    gcTime: 0,
    onSuccess: (user) => {
      queryClient.setQueryData(currentUserQueryKey, user)
    },
  })
}

export function useEnterCompany() {
  const queryClient = useQueryClient()

  return useMutation({
    mutationFn: (token: string) => serviceRegistry.currentUser.enter(token),
    gcTime: 0,
    onSuccess: (user) => {
      // Somebody else may have been signed in on this browser; nothing of theirs may stay on screen.
      queryClient.clear()
      queryClient.setQueryData(currentUserQueryKey, user)
    },
  })
}

export function useLogout() {
  const queryClient = useQueryClient()

  return useMutation({
    mutationFn: () => serviceRegistry.currentUser.logout(),
    onSuccess: () => {
      queryClient.clear()
    },
  })
}

export function useCompleteCredential() {
  return useMutation({
    mutationFn: (action: CredentialAction) =>
      serviceRegistry.currentUser.completeCredential(action),
    gcTime: 0,
  })
}

export function useRequestPasswordReset() {
  return useMutation({
    mutationFn: (email: string) => serviceRegistry.currentUser.requestPasswordReset(email),
    gcTime: 0,
  })
}
