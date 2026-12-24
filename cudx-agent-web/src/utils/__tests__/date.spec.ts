import { describe, expect, it } from 'vitest'
import {
  formatDate,
  formatDateTime,
  formatDuration,
  formatTimeOnly,
  formatTimeRange,
  formatWaitDuration,
  parseDateMs
} from '@/utils/date'

describe('date utils', () => {
  describe('parseDateMs', () => {
    it('returns null for empty or invalid values and ms for valid Date', () => {
      expect(parseDateMs(null)).toBeNull()
      expect(parseDateMs('')).toBeNull()
      expect(parseDateMs('invalid-date')).toBeNull()
      const date = new Date(2026, 11, 24, 16, 6, 22)
      expect(parseDateMs(date)).toBe(date.getTime())
    })
  })

  describe('formatDateTime', () => {
    it('returns fallback for null, undefined, or empty string', () => {
      expect(formatDateTime(null)).toBe('-')
      expect(formatDateTime(undefined)).toBe('-')
      expect(formatDateTime('')).toBe('-')
      expect(formatDateTime(null, 'N/A')).toBe('N/A')
    })

    it('formats a Date instance into YYYY-MM-DD HH:mm:ss', () => {
      const date = new Date(2026, 3, 5, 9, 8, 7)
      expect(formatDateTime(date)).toBe('2026-04-05 09:08:07')
    })

    it('formats a timestamp number into YYYY-MM-DD HH:mm:ss', () => {
      const date = new Date(2026, 11, 22, 16, 5, 30)
      expect(formatDateTime(date.getTime())).toBe('2026-12-22 16:05:30')
    })

    it('gracefully degrades invalid ISO-like strings', () => {
      expect(formatDateTime('invalid-T-value-1234567890')).toBe('invalid- -value-123')
    })
  })

  describe('formatDate', () => {
    it('returns fallback for empty input', () => {
      expect(formatDate(undefined)).toBe('-')
      expect(formatDate('', '--')).toBe('--')
    })

    it('formats a Date instance into YYYY-MM-DD', () => {
      const date = new Date(2026, 0, 9, 23, 59, 59)
      expect(formatDate(date)).toBe('2026-01-09')
    })

    it('slices invalid strings to 10 chars', () => {
      expect(formatDate('not-a-valid-date')).toBe('not-a-vali')
    })
  })

  describe('formatTimeOnly', () => {
    it('returns fallback for empty or invalid input', () => {
      expect(formatTimeOnly(null)).toBe('-')
      expect(formatTimeOnly('not-a-date', '00:00:00')).toBe('00:00:00')
    })

    it('formats a Date instance into HH:mm:ss', () => {
      const date = new Date(2026, 5, 15, 7, 4, 2)
      expect(formatTimeOnly(date)).toBe('07:04:02')
    })
  })

  describe('formatTimeRange', () => {
    it('formats ongoing, same-second, same-day, and cross-day ranges', () => {
      const s1 = new Date(2026, 11, 24, 16, 6, 22)
      const eSameDay = new Date(2026, 11, 24, 16, 8, 0)
      const eNextDay = new Date(2026, 11, 25, 0, 5, 10)

      expect(formatTimeRange(null, null)).toBe('-')
      expect(formatTimeRange(s1, null)).toBe('2026-12-24 16:06:22 ~ 进行中')
      expect(formatTimeRange(s1, new Date(s1.getTime() + 120))).toBe('2026-12-24 16:06:22')
      expect(formatTimeRange(s1, eSameDay)).toBe('2026-12-24 16:06:22 ~ 16:08:00')
      expect(formatTimeRange(s1, eNextDay)).toBe('2026-12-24 16:06:22 ~ 2026-12-25 00:05:10')
    })
  })

  describe('formatDuration', () => {
    it('formats ms, seconds, minutes, hours, and days adaptively', () => {
      expect(formatDuration(null)).toBe('-')
      expect(formatDuration(-5)).toBe('-')
      expect(formatDuration(0)).toBe('0ms')
      expect(formatDuration(52)).toBe('52ms')
      expect(formatDuration(999)).toBe('999ms')
      expect(formatDuration(1000)).toBe('1秒')
      expect(formatDuration(45200)).toBe('45.2秒')
      expect(formatDuration(59960)).toBe('1分')
      expect(formatDuration(98000)).toBe('1分38秒')
      expect(formatDuration(120000)).toBe('2分')
      expect(formatDuration(3900000)).toBe('1小时5分')
      expect(formatDuration(97200000)).toBe('1天3小时')
    })
  })

  describe('formatWaitDuration', () => {
    it('formats real-time wait duration cleanly in seconds or larger units', () => {
      expect(formatWaitDuration(0)).toBe('不足1秒')
      expect(formatWaitDuration(850)).toBe('不足1秒')
      expect(formatWaitDuration(12800)).toBe('12秒')
      expect(formatWaitDuration(98900)).toBe('1分38秒')
      expect(formatWaitDuration(3665000)).toBe('1小时1分')
    })
  })
})
