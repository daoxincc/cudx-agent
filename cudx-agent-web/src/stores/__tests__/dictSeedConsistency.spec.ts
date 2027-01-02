import { describe, expect, it } from 'vitest'

const sourceFiles = import.meta.glob<string>(
  ['../../**/*.vue', '../../**/*.ts', '!../../**/__tests__/**'],
  {
    query: '?raw',
    import: 'default',
    eager: true
  }
)

interface NodeFsMinimal {
  readFileSync(path: string, encoding: 'utf8'): string
}

interface NodePathMinimal {
  resolve(...paths: string[]): string
}

async function readInitSql(): Promise<string> {
  // 通过运行时变量加载 Node 内置模块，避免前端 tsconfig 未直接引入 @types/node 时触发静态类型检查报错
  const fsModuleId = 'node:fs'
  const pathModuleId = 'node:path'
  const fs = (await import(/* @vite-ignore */ fsModuleId)) as NodeFsMinimal
  const path = (await import(/* @vite-ignore */ pathModuleId)) as NodePathMinimal
  const cwd = (globalThis as unknown as { process: { cwd(): string } }).process.cwd()
  const initSqlPath = path.resolve(cwd, '../deploy/postgres/init.sql')
  return fs.readFileSync(initSqlPath, 'utf8')
}

function extractSeededDictCodes(sql: string): Set<string> {
  const codes = new Set<string>()
  const typeBlocks = sql.matchAll(/sys_dict_type[\s\S]*?VALUES[\s\S]*?;/g)
  for (const block of typeBlocks) {
    const matches = block[0].matchAll(/'default',\s*'([a-z0-9_]+)'/g)
    for (const m of matches) {
      codes.add(m[1])
    }
  }
  return codes
}

describe('dict seed consistency', () => {
  it('ensures every static dictionary code referenced in frontend exists in deploy/postgres/init.sql', async () => {
    const initSql = await readInitSql()
    const seededCodes = extractSeededDictCodes(initSql)
    expect(seededCodes.size).toBeGreaterThan(0)

    const missing: string[] = []

    for (const [relPath, content] of Object.entries(sourceFiles)) {
      const foundCodes = new Set<string>()

      // 1. <BizDict* code="xxx" />
      for (const m of content.matchAll(/<BizDict(?:Select|Tag|Radio|CheckBox)\b[^>]*?\bcode="([a-z0-9_]+)"/g)) {
        foundCodes.add(m[1])
      }
      // 2. useDict('a', 'b')
      for (const m of content.matchAll(/useDict\(([^)]+)\)/g)) {
        for (const inner of m[1].matchAll(/'([a-z0-9_]+)'/g)) {
          foundCodes.add(inner[1])
        }
      }
      // 3. dictStore.ensureDict('x') / getItems / getLabel / getTagType / findItem
      for (const m of content.matchAll(/dictStore\.(?:ensureDict|getItems|getLabel|getTagType|findItem)\(\s*'([a-z0-9_]+)'/g)) {
        foundCodes.add(m[1])
      }

      for (const code of foundCodes) {
        if (!seededCodes.has(code)) {
          missing.push(`${relPath} -> ${code}`)
        }
      }
    }

    expect(missing, `以下前端字典码未在 deploy/postgres/init.sql 中定义:\n${missing.join('\n')}`).toEqual([])
  })

  it('ensures every CudxTable view using BizDictTag declares matching useDict codes for parallel barrier loading', () => {
    const missingPreload: string[] = []

    for (const [relPath, content] of Object.entries(sourceFiles)) {
      if (!relPath.includes('/views/') || !relPath.endsWith('.vue')) continue
      if (!/<CudxTable\b/.test(content)) continue

      const tagCodes = new Set<string>()
      for (const m of content.matchAll(/<BizDictTag\b[^>]*?\bcode="([a-z0-9_]+)"/g)) {
        tagCodes.add(m[1])
      }
      if (tagCodes.size === 0) continue

      const declared = new Set<string>()
      for (const m of content.matchAll(/useDict\(([^)]+)\)/g)) {
        for (const inner of m[1].matchAll(/'([a-z0-9_]+)'/g)) {
          declared.add(inner[1])
        }
      }
      for (const m of content.matchAll(/:dict-codes="\[([^\]]+)\]"/g)) {
        for (const inner of m[1].matchAll(/'([a-z0-9_]+)'/g)) {
          declared.add(inner[1])
        }
      }

      for (const code of tagCodes) {
        if (!declared.has(code)) {
          missingPreload.push(`${relPath} 缺少 useDict('${code}') 声明`)
        }
      }
    }

    expect(
      missingPreload,
      `以下 CudxTable 页面使用了 BizDictTag 但未声明 useDict（会导致列表先出、字典标签空着再跳出）:\n${missingPreload.join('\n')}`
    ).toEqual([])
  })
})
