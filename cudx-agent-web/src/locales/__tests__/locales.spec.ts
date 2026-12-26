import { describe, expect, it } from 'vitest'
import zhCN from '../zh-CN'
import enUS from '../en-US'
import { EXTRA_I18N_LOCALES, SUPPORTED_LOCALES, normalizeLocaleCode } from '../registry'

function collectKeys(obj: Record<string, unknown>, prefix = ''): string[] {
  const keys: string[] = []
  for (const [k, v] of Object.entries(obj)) {
    const path = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === 'object' && !Array.isArray(v)) {
      keys.push(...collectKeys(v as Record<string, unknown>, path))
    } else {
      keys.push(path)
      expect(String(v || '').trim().length, `empty translation value for key "${path}"`).toBeGreaterThan(0)
    }
  }
  return keys.sort()
}

describe('i18n locales & registry', () => {
  it('keeps zh-CN and en-US message keys 100% aligned with non-empty values', () => {
    const zhKeys = collectKeys(zhCN as unknown as Record<string, unknown>)
    const enKeys = collectKeys(enUS as unknown as Record<string, unknown>)
    expect(enKeys).toEqual(zhKeys)
    expect(zhKeys.length).toBeGreaterThan(80)
  })

  it('normalizes browser/storage locale codes cleanly', () => {
    expect(normalizeLocaleCode('zh-CN')).toBe('zh-CN')
    expect(normalizeLocaleCode('zh_CN')).toBe('zh-CN')
    expect(normalizeLocaleCode('en')).toBe('en-US')
    expect(normalizeLocaleCode('en-GB')).toBe('en-US')
    expect(normalizeLocaleCode('fr-FR')).toBe('zh-CN')
    expect(normalizeLocaleCode(undefined)).toBe('zh-CN')
  })

  it('exposes extensible locale metadata for dynamic forms', () => {
    expect(SUPPORTED_LOCALES.length).toBeGreaterThanOrEqual(2)
    expect(EXTRA_I18N_LOCALES.some((l) => l.code === 'en-US')).toBe(true)
  })
})
