import { describe, expect, it } from 'vitest';
import {
  formatDateTimeInputInZone,
  parseDateTimeInZone,
  resolveTenantTimezone,
} from '@/utils/timezone';

describe('timezone 企业时区解析与回显工具', () => {
  it('按指定企业时区把 datetime-local 准确转换为 UTC ISO，不依赖浏览器时区', () => {
    // Asia/Shanghai (+08:00)
    expect(parseDateTimeInZone('2026-12-27T09:30', 'Asia/Shanghai')).toBe(
      '2026-12-27T01:30:00.000Z',
    );
    // Asia/Tokyo (+09:00)
    expect(parseDateTimeInZone('2026-12-27T09:30', 'Asia/Tokyo')).toBe('2026-12-27T00:30:00.000Z');
    // America/New_York 冬令时 (-05:00) 与 夏令时 (-04:00)
    expect(parseDateTimeInZone('2026-01-15T10:00', 'America/New_York')).toBe(
      '2026-01-15T15:00:00.000Z',
    );
    expect(parseDateTimeInZone('2026-07-15T10:00', 'America/New_York')).toBe(
      '2026-07-15T14:00:00.000Z',
    );
    // UTC
    expect(parseDateTimeInZone('2026-12-27T09:30', 'UTC')).toBe('2026-12-27T09:30:00.000Z');
  });

  it('将 UTC ISO 按企业时区正确格式化回 datetime-local，空值安全返回', () => {
    expect(formatDateTimeInputInZone('2026-12-27T01:30:00.000Z', 'Asia/Shanghai')).toBe(
      '2026-12-27T09:30',
    );
    expect(formatDateTimeInputInZone('2026-12-27T01:30:00.000Z', 'Asia/Tokyo')).toBe(
      '2026-12-27T10:30',
    );
    expect(parseDateTimeInZone('', 'Asia/Shanghai')).toBeNull();
    expect(formatDateTimeInputInZone(null, 'Asia/Shanghai')).toBe('');
    expect(resolveTenantTimezone(undefined)).toBe('Asia/Shanghai');
  });
});
