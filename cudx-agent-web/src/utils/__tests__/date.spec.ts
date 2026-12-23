import { describe, expect, it } from 'vitest'
import { formatDate, formatDateTime, formatTimeOnly } from '@/utils/date'

describe('date utils', () => {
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
})
