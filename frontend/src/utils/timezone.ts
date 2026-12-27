export const DEFAULT_TENANT_TIMEZONE = 'Asia/Shanghai';

export const COMMON_TIMEZONES = [
  'Asia/Shanghai',
  'Asia/Tokyo',
  'Asia/Singapore',
  'Europe/Berlin',
  'Europe/London',
  'America/New_York',
  'America/Los_Angeles',
  'UTC',
] as const;

export function resolveTenantTimezone(tenantTimezone?: string | null): string {
  const tz = tenantTimezone?.trim();
  return tz || DEFAULT_TENANT_TIMEZONE;
}

interface WallParts {
  year: number;
  month: number;
  day: number;
  hour: number;
  minute: number;
  second: number;
}

function getZoneParts(utcMs: number, timeZone: string): WallParts {
  const formatter = new Intl.DateTimeFormat('en-US', {
    timeZone,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hourCycle: 'h23',
  });
  const parts = formatter.formatToParts(new Date(utcMs));
  const map: Record<string, number> = {};
  for (const p of parts) {
    if (p.type !== 'literal') {
      map[p.type] = Number(p.value);
    }
  }
  return {
    year: map.year ?? 1970,
    month: map.month ?? 1,
    day: map.day ?? 1,
    hour: (map.hour ?? 0) === 24 ? 0 : (map.hour ?? 0),
    minute: map.minute ?? 0,
    second: map.second ?? 0,
  };
}

/**
 * 将 `<input type="datetime-local">` 值（YYYY-MM-DDTHH:mm 或含秒）按指定企业时区解释为 UTC ISO-8601 字符串。
 * 不依赖浏览器本地时区，使用原生 Intl 迭代收敛以正确处理含夏令时的时区偏移。
 */
export function parseDateTimeInZone(
  localValue: string | null | undefined,
  timeZone?: string | null,
): string | null {
  if (!localValue || !localValue.trim()) return null;
  const match = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2}))?$/.exec(localValue.trim());
  if (!match) return null;

  const target: WallParts = {
    year: Number(match[1]),
    month: Number(match[2]),
    day: Number(match[3]),
    hour: Number(match[4]),
    minute: Number(match[5]),
    second: match[6] ? Number(match[6]) : 0,
  };

  const tz = resolveTenantTimezone(timeZone);
  const desiredUtcWallMs = Date.UTC(
    target.year,
    target.month - 1,
    target.day,
    target.hour,
    target.minute,
    target.second,
  );

  // 迭代 3 轮即可稳定收敛（包括夏令时切换边界）
  let candidateMs = desiredUtcWallMs;
  for (let i = 0; i < 3; i++) {
    const actual = getZoneParts(candidateMs, tz);
    const actualWallMs = Date.UTC(
      actual.year,
      actual.month - 1,
      actual.day,
      actual.hour,
      actual.minute,
      actual.second,
    );
    const diffMs = desiredUtcWallMs - actualWallMs;
    if (diffMs === 0) break;
    candidateMs += diffMs;
  }

  return new Date(candidateMs).toISOString();
}

/**
 * 将后端返回的确定时刻（ISO-8601）按指定企业时区格式化为 `<input type="datetime-local">` 所需的 YYYY-MM-DDTHH:mm。
 */
export function formatDateTimeInputInZone(
  isoString: string | null | undefined,
  timeZone?: string | null,
): string {
  if (!isoString) return '';
  const ms = Date.parse(isoString);
  if (!Number.isFinite(ms)) return '';
  const tz = resolveTenantTimezone(timeZone);
  const p = getZoneParts(ms, tz);
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${p.year}-${pad(p.month)}-${pad(p.day)}T${pad(p.hour)}:${pad(p.minute)}`;
}
