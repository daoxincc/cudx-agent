import { generateKeyPairSync } from 'node:crypto'
import { expect, test } from '@playwright/test'

function createTestRsaPublicKeyBase64(): string {
  const { publicKey } = generateKeyPairSync('rsa', {
    modulusLength: 2048,
    publicKeyEncoding: { type: 'spki', format: 'der' },
    privateKeyEncoding: { type: 'pkcs8', format: 'der' }
  })
  return publicKey.toString('base64')
}

test.describe('认证与登录页 E2E', () => {
  test('未登录访问根路径时自动重定向到登录页并渲染核心元素', async ({ page }) => {
    await page.goto('/')

    await expect(page).toHaveURL(/\/login$/)
    await expect(page.getByRole('heading', { name: '自主 Agent 工作台' })).toBeVisible()
    await expect(page.getByPlaceholder(/请输入用户名/)).toBeVisible()
    await expect(page.getByPlaceholder('请输入密码')).toBeVisible()
    await expect(page.getByRole('button', { name: '登录' })).toBeVisible()
  })

  test('空表单提交时展示必填校验提示', async ({ page }) => {
    await page.goto('/login')

    await page.getByRole('button', { name: '登录' }).click()
    await expect(page.getByText('请输入用户名和密码')).toBeVisible()
  })

  test('点击演示账号快捷按钮可自动填充表单', async ({ page }) => {
    await page.goto('/login')

    await page.getByRole('button', { name: /admin \/ admin123/ }).click()
    await expect(page.getByPlaceholder(/请输入用户名/)).toHaveValue('admin')
    await expect(page.getByPlaceholder('请输入密码')).toHaveValue('admin123')
  })

  test('登录成功后完成密码加密提交并跳转至动态路由', async ({ page }) => {
    const publicKeyBase64 = createTestRsaPublicKeyBase64()
    let capturedEncryptedPassword = ''

    // 兜底拦截工作台布局可能发出的非核心后台请求（Playwright 按后注册优先匹配）
    await page.route('**/api/v1/**', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 0, message: 'OK', data: [] })
      })
    })

    await page.route('**/api/v1/auth/captcha/policy**', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          message: 'OK',
          data: { mode: 'DISABLED', required: false, failThreshold: 3 }
        })
      })
    })

    await page.route('**/api/v1/crypto/public-key', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          message: 'OK',
          data: {
            kid: 'e2e-test-kid',
            algorithm: 'RSA-OAEP-256',
            publicKey: publicKeyBase64,
            publicKeyPem: ''
          }
        })
      })
    })

    await page.route('**/api/v1/auth/login', async (route) => {
      const payload = route.request().postDataJSON() as { username?: string; password?: string }
      capturedEncryptedPassword = payload.password || ''
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          message: 'OK',
          data: {
            accessToken: 'e2e-mock-access-token',
            refreshToken: 'e2e-mock-refresh-token',
            tokenType: 'Bearer',
            expiresIn: 3600,
            user: {
              id: 'e2e-user-1',
              username: 'admin',
              nickname: 'E2E 管理员',
              email: 'admin@example.com',
              status: 'ACTIVE',
              isAdmin: true,
              activeOrgId: '',
              activeOrgCode: '',
              activeOrgName: '',
              dataScope: 'SELF',
              allowedOrgIds: [],
              availableOrgs: [],
              roles: ['ADMIN'],
              permissions: [],
              allowedSkills: [],
              menus: []
            }
          }
        })
      })
    })

    // 兜底拦截工作台布局可能发出的非核心后台请求（如未读通知）
    await page.route('**/api/v1/notify/**', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 0, message: 'OK', data: 0 })
      })
    })

    await page.goto('/login')
    await page.getByRole('button', { name: /admin \/ admin123/ }).click()
    await page.getByRole('button', { name: '登录' }).click()

    await expect(page).toHaveURL(/\/no-org$/)
    expect(capturedEncryptedPassword.startsWith('ENC:')).toBe(true)
  })

  test('开启人机验证策略时点击登录弹出滑块验证弹窗', async ({ page }) => {
    const tinyPng = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=='

    await page.route('**/api/v1/auth/captcha/policy**', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          message: 'OK',
          data: { mode: 'ALWAYS', required: true, failThreshold: 3 }
        })
      })
    })

    await page.route('**/api/v1/auth/captcha/challenge', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          message: 'OK',
          data: {
            captchaId: 'e2e-captcha-1',
            backgroundImage: tinyPng,
            sliderImage: tinyPng,
            canvasWidth: 320,
            canvasHeight: 160,
            sliderSize: 60,
            sliderY: 42,
            expiresInSeconds: 120
          }
        })
      })
    })

    await page.goto('/login')
    await page.getByRole('button', { name: /admin \/ admin123/ }).click()
    await page.getByRole('button', { name: '登录' }).click()

    await expect(page.getByRole('heading', { name: '安全验证' })).toBeVisible()
    await expect(page.getByText('向右拖动滑块完成拼图')).toBeVisible()
  })
})
