import { computed, reactive } from 'vue';
import { fetchCurrentUser, loginRequest, logoutRequest } from '@/api/auth';
import { clearGlobalOptions } from '@/stores/options';
import { configureApiClient } from '@/api/client';
import { clearPending } from '@/api/recovery';
import type { LoginPayload, SessionUser } from '@/types/auth';
import { ApiError } from '@/types/api';

interface AuthState {
  user: SessionUser | null;
  hydrated: boolean;
  hydrating: boolean;
  sessionExpiredNotice: string | null;
}

const state = reactive<AuthState>({
  user: null,
  hydrated: false,
  hydrating: false,
  sessionExpiredNotice: null,
});

let generation = 0;
let hydratePromise: Promise<SessionUser | null> | null = null;
let onSessionInvalidated: (() => void) | null = null;

function clearUserState(notice?: string): void {
  generation++;
  clearPending();
  clearGlobalOptions();
  state.user = null;
  state.sessionExpiredNotice = notice ?? null;
  // 退出或失效时清空非持久化用户态缓存，避免跨账号残留
  try {
    sessionStorage.clear();
  } catch {
    // 忽略受限环境
  }
}

configureApiClient({
  getCsrfToken: () => state.user?.csrf ?? null,
  onUnauthorized: () => {
    const hadUser = state.user !== null;
    clearUserState(hadUser ? '当前登录状态已失效，请重新登录。' : undefined);
    state.hydrated = true;
    if (hadUser) {
      onSessionInvalidated?.();
    }
  },
});

export function registerSessionInvalidatedCallback(cb: () => void): void {
  onSessionInvalidated = cb;
}

export async function hydrateSession(force = false): Promise<SessionUser | null> {
  if (state.hydrated && !force) {
    return state.user;
  }
  if (hydratePromise && !force) {
    return hydratePromise;
  }
  const current = ++generation;
  state.hydrating = true;
  hydratePromise = fetchCurrentUser()
    .then((user) => {
      if (current !== generation) return state.user;
      clearGlobalOptions();
      state.user = user;
      state.hydrated = true;
      state.sessionExpiredNotice = null;
      return user;
    })
    .catch((err: unknown) => {
      if (current !== generation) return state.user;
      if (err instanceof ApiError && err.status === 401) {
        state.user = null;
        state.hydrated = true;
        return null;
      }
      // 网络或其他错误时也不伪造登录态，允许后续重试
      state.user = null;
      state.hydrated = true;
      return null;
    })
    .finally(() => {
      state.hydrating = false;
      hydratePromise = null;
    });
  return hydratePromise;
}

export async function login(payload: LoginPayload): Promise<SessionUser> {
  const user = await loginRequest(payload);
  generation++;
  clearPending();
  clearGlobalOptions();
  state.user = user;
  state.hydrated = true;
  state.sessionExpiredNotice = null;
  return user;
}

export function invalidateLocalSession(notice?: string): void {
  clearUserState(notice);
  state.hydrated = true;
}

export async function logout(): Promise<void> {
  try {
    if (state.user) {
      await logoutRequest();
    }
  } finally {
    clearUserState();
    state.hydrated = true;
  }
}

export function resetAuthForTest(): void {
  state.user = null;
  state.hydrated = false;
  state.hydrating = false;
  state.sessionExpiredNotice = null;
  hydratePromise = null;
}

export function setSessionUserForTest(user: SessionUser | null): void {
  state.user = user;
  state.hydrated = true;
  state.hydrating = false;
}

export function hasPermission(permission: string): boolean {
  const perms = state.user?.permissions;
  if (!perms) return false;
  return perms.includes('*') || perms.includes(permission);
}

export function hasAnyPermission(permissions?: readonly string[]): boolean {
  if (!permissions || permissions.length === 0) return true;
  return permissions.some((p) => hasPermission(p));
}

export function hasAnyRole(roles?: readonly string[]): boolean {
  if (!roles || roles.length === 0) return true;
  const userRoles = state.user?.roles ?? [];
  return roles.some((r) => userRoles.includes(r));
}

export function useAuth() {
  return {
    user: computed(() => state.user),
    isAuthenticated: computed(() => state.user !== null),
    hydrated: computed(() => state.hydrated),
    hydrating: computed(() => state.hydrating),
    sessionExpiredNotice: computed(() => state.sessionExpiredNotice),
    clearNotice: () => {
      state.sessionExpiredNotice = null;
    },
    hydrateSession,
    login,
    logout,
    hasPermission,
    hasAnyPermission,
    hasAnyRole,
  };
}
