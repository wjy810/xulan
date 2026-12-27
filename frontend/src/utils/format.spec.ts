import { describe, expect, it } from 'vitest';
import { getErrorGuidance } from '@/utils/errors';
import { formatRate, formatServerPercent } from '@/utils/format';

describe('B-031 统计口径与业务错误码引导 (BT-26 / BT-28)', () => {
  it('按 B-031 口径精确展示一位小数百分比，分母为 0 或 null 显示“不适用”', () => {
    expect(formatRate(7, 9)).toBe('77.8%');
    expect(formatRate(5, 7)).toBe('71.4%');
    expect(formatRate(5, 9)).toBe('55.6%');
    expect(formatRate(0, 0)).toBe('不适用');

    expect(formatServerPercent(77.8)).toBe('77.8%');
    expect(formatServerPercent(null)).toBe('不适用');
    expect(formatServerPercent(undefined)).toBe('不适用');
  });

  it('关键业务错误码具备明确中文动作引导', () => {
    expect(getErrorGuidance('STALE_SNAPSHOT').retryable).toBe(true);
    expect(getErrorGuidance('TRANSLATION_PENDING').actionHint).toContain('翻译');
    expect(getErrorGuidance('DELIVERY_FAILED').actionHint).toContain('重试');
    expect(getErrorGuidance('NOTICE_FAILED').actionHint).toContain('仅重试通知');
    expect(getErrorGuidance('GRANT_EXPIRED').actionHint).toContain('旧版');
  });
});
