import { defineConfig, devices } from '@playwright/test'

const baseURL = process.env.E2E_BASE_URL || 'http://127.0.0.1:5173'

/**
 * 前后端完整联调 E2E 配置（零 Mock，直连真实网关、微服务与数据库）。
 * 运行示例：
 *   E2E_BASE_URL=https://your-sit-host E2E_USERNAME=admin E2E_PASSWORD=*** pnpm run test:e2e:fullstack
 */
export default defineConfig({
  testDir: './e2e-fullstack',
  fullyParallel: false,
  workers: 1,
  retries: process.env.CI ? 1 : 0,
  timeout: 60_000,
  expect: {
    timeout: 15_000
  },
  reporter: [['list'], ['html', { outputFolder: 'playwright-report-fullstack', open: 'never' }]],
  outputDir: 'test-results-fullstack',
  use: {
    baseURL,
    locale: 'zh-CN',
    ignoreHTTPSErrors: process.env.E2E_IGNORE_HTTPS_ERRORS === 'true',
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    video: 'retain-on-failure'
  },
  projects: [
    {
      name: 'chromium',
      use: { ...devices['Desktop Chrome'] }
    }
  ]
})
