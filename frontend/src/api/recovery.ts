/** Persist only a digest and a random request identifier. Never store form data or credentials. */
const pending = new Map<string, string>();
const prefix = 'xulan:pending:';

export async function commandSlot(
  path: string,
  body: BodyInit | undefined,
  session: string | null,
): Promise<string | null> {
  if (
    !session ||
    !globalThis.crypto?.subtle ||
    typeof body !== 'string' ||
    ['/api/profile', '/api/logout', '/api/login', '/api/activate'].includes(path)
  )
    return null;
  const input = new TextEncoder().encode(JSON.stringify([session, path, body]));
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', input));
  return prefix + Array.from(digest, (b) => b.toString(16).padStart(2, '0')).join('');
}

export function findPending(key: string | null): string | undefined {
  if (!key) return;
  try {
    return sessionStorage.getItem(key) ?? pending.get(key);
  } catch {
    return pending.get(key);
  }
}

export function remember(key: string | null, id: string): void {
  if (!key) return;
  pending.set(key, id);
  try {
    sessionStorage.setItem(key, id);
  } catch {
    /* tab-only fallback */
  }
}

export function finished(key: string | null, id: string): void {
  if (!key || findPending(key) !== id) return;
  pending.delete(key);
  try {
    sessionStorage.removeItem(key);
  } catch {
    /* storage disabled */
  }
}

export function clearPending(): void {
  pending.clear();
  try {
    for (let i = sessionStorage.length - 1; i >= 0; i--) {
      const key = sessionStorage.key(i);
      if (key?.startsWith(prefix)) sessionStorage.removeItem(key);
    }
  } catch {
    /* storage disabled */
  }
}
