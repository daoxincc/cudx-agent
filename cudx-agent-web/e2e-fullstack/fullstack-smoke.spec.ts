import { expect, test, type Page } from '@playwright/test'

const BASE_URL = process.env.E2E_BASE_URL || 'http://127.0.0.1:5173'
const USERNAME = process.env.E2E_USERNAME || 'admin'
const PASSWORD = process.env.E2E_PASSWORD || 'admin123'

/**
 * 通过真实登录页完成 RSA 加密登录，并返回签发的 Access Token。
 */
async function loginRealAccount(page: Page): Promise<string> {
  await page.goto('/login')
  await page.getByPlaceholder(/请输入用户名/).fill(USERNAME)
  await page.getByPlaceholder('请输入密码').fill(PASSWORD)

  const [loginRes] = await Promise.all([
    page.waitForResponse((res) => res.url().includes('/api/v1/auth/login') && res.request().method() === 'POST'),
    page.getByRole('button', { name: '登录' }).click()
  ])

  const reqPayload = loginRes.request().postDataJSON() as { password?: string } | null
  expect(reqPayload?.password?.startsWith('ENC:'), '密码必须经网关公钥加密后传输').toBe(true)
  expect(loginRes.status()).toBe(200)

  const json = (await loginRes.json()) as { code: number; data?: { accessToken?: string } }
  expect(json.code).toBe(0)
  expect(json.data?.accessToken).toBeTruthy()

  await expect(page).not.toHaveURL(/\/login$/)
  const storedToken = await page.evaluate(() => window.localStorage.getItem('cudx_access_token') || '')
  expect(storedToken).toBeTruthy()
  return storedToken
}

test.describe('前后端完整联调冒烟 E2E（零 Mock）', () => {
  test('真实网关鉴权：未携带 Token 访问受保护接口返回 401', async ({ request }) => {
    const res = await request.get(`${BASE_URL}/api/v1/sessions`)
    expect(res.status()).toBe(401)
  })

  test('真实登录 -> 知识库落库创建与刷新验证 -> 自动清理脏数据', async ({ page, request }) => {
    const token = await loginRealAccount(page)
    const kbName = `E2E联调知识库_${Date.now()}`
    let createdKbId = ''

    try {
      await page.goto('/ai/kb')
      await expect(page.getByRole('button', { name: /新建知识库/ })).toBeVisible()
      await page.getByRole('button', { name: /新建知识库/ }).click()

      const dialog = page.getByRole('dialog', { name: '新建知识库' })
      await expect(dialog).toBeVisible()
      await dialog.getByPlaceholder('如 产品文档 / 技术规范').fill(kbName)
      await dialog.getByPlaceholder('可选，简要说明知识库用途').fill('自动化全栈联调临时数据，测试后自动清理')

      const [createRes] = await Promise.all([
        page.waitForResponse((res) => res.url().endsWith('/api/v1/kb') && res.request().method() === 'POST'),
        dialog.getByRole('button', { name: '创建' }).click()
      ])

      expect(createRes.status()).toBe(200)
      const createJson = (await createRes.json()) as { code: number; data?: { id?: string } }
      expect(createJson.code).toBe(0)
      createdKbId = createJson.data?.id || ''
      expect(createdKbId).toBeTruthy()

      await expect(page.getByText(kbName).first()).toBeVisible()

      // 整页刷新确认已真实持久化至数据库
      await page.reload()
      await expect(page.getByText(kbName).first()).toBeVisible()
    } finally {
      if (createdKbId) {
        const delRes = await request.delete(`${BASE_URL}/api/v1/kb/${createdKbId}`, {
          headers: { Authorization: `Bearer ${token}` }
        })
        expect(delRes.status()).toBe(200)
      }
    }
  })

  test('真实登录 -> 工作流我的待办 / 我发起的 / 抄送我的接口联调', async ({ page }) => {
    await loginRealAccount(page)

    const [todoRes] = await Promise.all([
      page.waitForResponse((res) => res.url().includes('/api/v1/workflow/tasks/my')),
      page.goto('/workflow/tasks')
    ])
    expect(todoRes.status()).toBe(200)
    expect(((await todoRes.json()) as { code: number }).code).toBe(0)

    const [startedRes] = await Promise.all([
      page.waitForResponse((res) => res.url().includes('/api/v1/workflow/instances/my')),
      page.getByRole('tab', { name: '我发起的' }).click()
    ])
    expect(startedRes.status()).toBe(200)
    expect(((await startedRes.json()) as { code: number }).code).toBe(0)

    const [ccRes] = await Promise.all([
      page.waitForResponse((res) => res.url().includes('/api/v1/workflow/cc/my')),
      page.getByRole('tab', { name: '抄送我的' }).click()
    ])
    expect(ccRes.status()).toBe(200)
    expect(((await ccRes.json()) as { code: number }).code).toBe(0)
  })

  test('真实登录 -> AI 对话工作台会话与模型元数据联调', async ({ page }) => {
    await loginRealAccount(page)

    const [sessionsRes, modelsRes] = await Promise.all([
      page.waitForResponse((res) => res.url().endsWith('/api/v1/sessions') && res.request().method() === 'GET'),
      page.waitForResponse((res) => res.url().includes('/api/v1/models') && res.request().method() === 'GET'),
      page.goto('/ai/chat')
    ])

    expect(sessionsRes.status()).toBe(200)
    expect(((await sessionsRes.json()) as { code: number }).code).toBe(0)
    expect(modelsRes.status()).toBe(200)
    expect(((await modelsRes.json()) as { code: number }).code).toBe(0)
    await expect(page.locator('textarea').first()).toBeVisible()
  })
})
