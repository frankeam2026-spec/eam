import dayjs from 'dayjs';
import { tr } from '../i18n';

/** Local calendar ranges; never convert business dates through UTC. */
function dayRange(start: Date, end: Date): [Date, Date] {
  start.setHours(0, 0, 0, 0);
  end.setHours(23, 59, 59, 999);
  return [start, end];
}
function recent(days: number): [Date, Date] {
  const end = new Date();
  const start = new Date(end);
  start.setDate(start.getDate() - days + 1);
  return dayRange(start, end);
}
const today = {
  get text() { return tr('component.el.datepicker.today'); },
  value: () => recent(1),
};
const yesterday = {
  get text() { return tr('dateRange.yesterday'); },
  value: () => {
    const date = new Date();
    date.setDate(date.getDate() - 1);
    return dayRange(new Date(date), date);
  },
};
const last7 = {
  get text() { return tr('ui.equipment.text0055'); },
  value: () => recent(7),
};
const lastMonth = {
  get text() { return tr('component.el.datepicker.prevMonth'); },
  value: () => {
    const now = new Date();
    return dayRange(
      new Date(now.getFullYear(), now.getMonth() - 1, 1),
      new Date(now.getFullYear(), now.getMonth(), 0),
    );
  },
};
const thisMonth = {
  get text() { return tr('ui.equipment.text0056'); },
  value: () => {
    const now = new Date();
    return dayRange(new Date(now.getFullYear(), now.getMonth(), 1), now);
  },
};

export const dateRangeShortcuts = [
  today,
  yesterday,
  last7,
  ...[14, 30].map((days) => ({ text: `最近${days}天`, value: () => recent(days) })),
  lastMonth,
  thisMonth,
];

export const analyticsDateRangeShortcuts = [
  today,
  yesterday,
  last7,
  thisMonth,
  lastMonth,
  {
    get text() { return tr('dateRange.lastYear'); },
    value: () => {
      const now = dayjs();
      return dayRange(now.subtract(1, 'year').toDate(), now.toDate());
    },
  },
];
