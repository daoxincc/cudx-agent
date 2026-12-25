import { describe, expect, it } from 'vitest'
import {
  buildTabularSheet,
  extractFileExtension,
  formatFileBytes,
  formatJsonPretty,
  formatSpreadsheetCell,
  parseCsvMatrix,
  resolveFilePreviewKind
} from '../filePreview'

describe('filePreview 工具函数', () => {
  it('能正确识别各类支持与不支持的文件预览类型', () => {
    expect(resolveFilePreviewKind('avatar.PNG')).toBe('image')
    expect(resolveFilePreviewKind('photo', 'image/webp')).toBe('image')
    expect(resolveFilePreviewKind('contract.pdf')).toBe('pdf')
    expect(resolveFilePreviewKind('spec.docx')).toBe('docx')
    expect(resolveFilePreviewKind('report.xlsx')).toBe('xlsx')
    expect(resolveFilePreviewKind('README.md')).toBe('markdown')
    expect(resolveFilePreviewKind('metrics.csv')).toBe('csv')
    expect(resolveFilePreviewKind('config.json')).toBe('json')
    expect(resolveFilePreviewKind('Main.java')).toBe('text')
    expect(resolveFilePreviewKind('page.html', 'text/html')).toBe('text')
    expect(resolveFilePreviewKind('voice.mp3')).toBe('audio')
    expect(resolveFilePreviewKind('demo.mp4')).toBe('video')
    expect(resolveFilePreviewKind('archive.zip', 'application/zip')).toBe('unsupported')
    expect(resolveFilePreviewKind('slides.pptx')).toBe('unsupported')
  })

  it('能提取扩展名并格式化文件体积', () => {
    expect(extractFileExtension('report.final.PDF')).toBe('pdf')
    expect(extractFileExtension('noext', '.DOCX')).toBe('docx')
    expect(extractFileExtension('noext')).toBe('')

    expect(formatFileBytes(0)).toBe('0 B')
    expect(formatFileBytes(512)).toBe('512 B')
    expect(formatFileBytes(1536)).toBe('1.50 KB')
    expect(formatFileBytes(5 * 1024 * 1024)).toBe('5.00 MB')
  })

  it('能安全美化合法 JSON 并在非法时回退原始文本', () => {
    const ok = formatJsonPretty('{"a":1,"b":[2,3]}')
    expect(ok.valid).toBe(true)
    expect(ok.formatted).toContain('\n  "a": 1,')

    const bad = formatJsonPretty('{invalid json')
    expect(bad.valid).toBe(false)
    expect(bad.formatted).toBe('{invalid json')
  })

  it('能正确解析 RFC 4180 CSV（含双引号、逗号、转义引号和内嵌换行）', () => {
    const csv = '\uFEFF姓名,部门,备注\r\n"张,三",研发部,"包含""引号""与\n换行"\r\n李四,产品部,正常\r\n\r\n'
    const matrix = parseCsvMatrix(csv)
    expect(matrix).toHaveLength(3)
    expect(matrix[0]).toEqual(['姓名', '部门', '备注'])
    expect(matrix[1]).toEqual(['张,三', '研发部', '包含"引号"与\n换行'])
    expect(matrix[2]).toEqual(['李四', '产品部', '正常'])
  })

  it('能将电子表格二维数组构建为表格数据并按上限截断', () => {
    expect(formatSpreadsheetCell(null)).toBe('')
    expect(formatSpreadsheetCell(true)).toBe('TRUE')
    expect(formatSpreadsheetCell(new Date(2026, 11, 25, 0, 0, 0))).toBe('2026-12-25')
    expect(formatSpreadsheetCell(new Date(2026, 11, 25, 9, 30, 5))).toBe('2026-12-25 09:30:05')

    const sheet = buildTabularSheet(
      '汇总',
      [
        ['名称', '', '数量'],
        ['苹果', '红', 10],
        ['香蕉', '黄', 20],
        ['橘子', '橙', 30]
      ],
      2
    )
    expect(sheet.columns).toEqual([
      { key: 'c_0', label: '名称' },
      { key: 'c_1', label: '列 2' },
      { key: 'c_2', label: '数量' }
    ])
    expect(sheet.totalRows).toBe(3)
    expect(sheet.truncated).toBe(true)
    expect(sheet.rows).toHaveLength(2)
    expect(sheet.rows[0]).toEqual({ c_0: '苹果', c_1: '红', c_2: '10' })
  })
})
