import { describe, expect, it } from 'vitest'

interface NodeFsMinimal {
  readFileSync(path: string, encoding: 'utf8'): string
}

interface NodePathMinimal {
  resolve(...paths: string[]): string
}

async function readThemeCss(): Promise<string> {
  // 通过运行时变量加载 Node 内置模块，避免前端 tsconfig 未引入 @types/node 时触发 vue-tsc 报错
  const fsModuleId = 'node:fs'
  const pathModuleId = 'node:path'
  const fs = (await import(/* @vite-ignore */ fsModuleId)) as NodeFsMinimal
  const path = (await import(/* @vite-ignore */ pathModuleId)) as NodePathMinimal
  const cwd = (globalThis as unknown as { process: { cwd(): string } }).process.cwd()
  return fs.readFileSync(path.resolve(cwd, 'src/styles/theme.css'), 'utf8')
}

describe('theme.css 层叠优先级防回归', () => {
  it('亮色与暗色根变量选择器优先级高于第三方库后注入的 :root 与 html.dark', async () => {
    const themeCss = await readThemeCss()
    // 禁止裸 :root 块，防止懒加载 chunk（如 vue-element-plus-x / Element Plus 按需样式）后注入 :root { --el-color-primary: #409eff } 覆盖主题主色
    expect(themeCss).toMatch(/html:root\s*\{/)
    expect(themeCss).not.toMatch(/(^|\n)\s*:root\s*\{/)

    // 暗色根变量必须高于 html:root（0,1,1）与 Element Plus dark/css-vars.css 的 html.dark（0,1,1）
    expect(themeCss).toMatch(/html\.dark:root\s*\{/)
    expect(themeCss).not.toMatch(/(^|\n)\s*html\.dark\s*\{/)
  })

  it('亮色与暗色均显式定义了品牌主色 --el-color-primary 且不为 Element Plus 默认 #409eff', async () => {
    const themeCss = await readThemeCss()
    const matches = [...themeCss.matchAll(/--el-color-primary:\s*(#[0-9a-fA-F]{6})\s*;/g)].map((m) =>
      m[1].toLowerCase()
    )
    expect(matches.length).toBeGreaterThanOrEqual(2)
    expect(matches).not.toContain('#409eff')
  })
})
