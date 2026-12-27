import { http } from '@/api/client';
import type {
  ActivatePayload,
  LoginPayload,
  ProfileUpdatePayload,
  SessionUser,
  TenantSettings,
} from '@/types/auth';
import type { IdResult } from '@/types/api';
import type { MemberItem } from '@/types/domain';

export function fetchCurrentUser(signal?: AbortSignal): Promise<SessionUser> {
  return http.get<SessionUser>('/api/me', {
    signal,
    suppressUnauthorizedHandler: true,
  });
}

export function loginRequest(payload: LoginPayload): Promise<SessionUser> {
  return http.post<SessionUser>('/api/login', payload, {
    skipCsrf: true,
    suppressUnauthorizedHandler: true,
  });
}

export function logoutRequest(): Promise<void> {
  return http.post<void>('/api/logout', {}, { suppressUnauthorizedHandler: true });
}

export function activateAccountRequest(payload: ActivatePayload): Promise<IdResult> {
  return http.post<IdResult>('/api/activate', payload, {
    skipCsrf: true,
    suppressUnauthorizedHandler: true,
  });
}

export function fetchMyProfile(signal?: AbortSignal): Promise<MemberItem> {
  return http.get<MemberItem>('/api/profile', { signal });
}

export function updateMyProfile(payload: ProfileUpdatePayload): Promise<IdResult> {
  return http.post<IdResult>('/api/profile', payload);
}

export function fetchTenantSettings(signal?: AbortSignal): Promise<TenantSettings> {
  return http.get<TenantSettings>('/api/settings', { signal });
}

export function updateTenantSettings(payload: TenantSettings): Promise<IdResult> {
  return http.post<IdResult>('/api/settings', payload);
}
