import { createI18n } from 'vue-i18n'
import { describe, expect, it } from 'vitest'
import zhCN from '../zh-CN'
import enUS from '../en-US'
import { ensureLocaleLoaded, i18n } from '../index'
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

  it('compiles every zh-CN and en-US message cleanly without vue-i18n syntax errors', () => {
    const testI18n = createI18n({
      legacy: false,
      locale: 'zh-CN',
      fallbackLocale: false,
      missingWarn: false,
      fallbackWarn: false,
      messages: {
        'zh-CN': zhCN,
        'en-US': enUS
      }
    })
    const keys = collectKeys(zhCN as unknown as Record<string, unknown>)
    const failures: string[] = []
    for (const locale of ['zh-CN', 'en-US'] as const) {
      testI18n.global.locale.value = locale
      for (const key of keys) {
        try {
          testI18n.global.t(key)
        } catch (err: unknown) {
          const msg = err instanceof Error ? err.message : String(err)
          failures.push(`[${locale}] ${key}: ${msg}`)
        }
      }
    }
    expect(failures, failures.join('\n')).toEqual([])

    // 抽样校验含特殊字符（@、JSON 花括号、双花括号、管道符）的文案能完整按字面渲染，不被截断或转义破坏
    testI18n.global.locale.value = 'zh-CN'
    expect(testI18n.global.t('system.user.emailPlaceholder')).toBe('可选，如 alice@company.com')
    expect(testI18n.global.t('components.workflow.extraParamsPlaceholder')).toBe('选填，如 {"action": "APPROVE"}')
    expect(testI18n.global.t('workflow.nodeConfig.ai.fieldExprExample')).toBe('{{start.字段}}')
    expect(
      testI18n.global.t('trace.trendTooltip', {
        bucket: '10:00',
        total: 12,
        ok: 11,
        err: 1,
        ttft: '120ms',
        tokens: 500,
        cost: '$0.01'
      })
    ).toBe('10:00 | 总运行 12（成功 11 / 错误 1）| 平均 TTFT 120ms | Token 500 | 费用 $0.01')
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

  it('lazy-loads non-default locale messages on demand', async () => {
    const loaded = await ensureLocaleLoaded('en-US')
    expect(loaded).toBe('en-US')
    i18n.global.locale.value = 'en-US'
    expect(i18n.global.t('common.search')).toBe('Search')
    i18n.global.locale.value = 'zh-CN'
  })
})
