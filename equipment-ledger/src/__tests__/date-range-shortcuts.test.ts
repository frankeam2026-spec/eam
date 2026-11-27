import dayjs from 'dayjs';
import { expect, it, vi } from 'vitest';
import { analyticsDateRangeShortcuts } from '../query/dateRangeShortcuts';

it('resolves calendar shortcuts from today, including a leap-day anniversary', () => {
  vi.useFakeTimers();
  try {
    vi.setSystemTime(new Date(2024, 1, 29, 12));
    expect(analyticsDateRangeShortcuts.map(({ value }) =>
      value().map((date) => dayjs(date).format('YYYY-MM-DD')),
    )).toEqual([
      ['2024-02-29', '2024-02-29'],
      ['2024-02-28', '2024-02-28'],
      ['2024-02-23', '2024-02-29'],
      ['2024-02-01', '2024-02-29'],
      ['2024-01-01', '2024-01-31'],
      ['2023-02-28', '2024-02-29'],
    ]);
  } finally {
    vi.useRealTimers();
  }
});
