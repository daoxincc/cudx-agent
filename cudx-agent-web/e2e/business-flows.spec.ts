import { expect, test, type Page } from '@playwright/test'

function buildMockProfile(activeOrgId = 'org-rd', activeOrgName = '研发中心') {
  return {
    id: 'e2e-user-1',
    username: 'admin',
    nickname: 'E2E 管理员',
    email: 'admin@example.com',
    status: 'ACTIVE',
    isAdmin: true,
    activeOrgId,
    activeOrgCode: activeOrgId === 'org-rd' ? 'RD' : 'FIN',
    activeOrgName,
    dataScope: 'ALL',
    allowedOrgIds: ['org-rd', 'org-fin'],
    availableOrgs: [
      {
        orgId: 'org-rd',
        orgCode: 'RD',
        orgName: '研发中心',
        positionTitle: '架构师',
        primary: true,
        roles: ['ADMIN']
      },
      {
        orgId: 'org-fin',
        orgCode: 'FIN',
        orgName: '财务中心',
        positionTitle: '财务审核',
        primary: false,
        roles: ['ADMIN']
      }
    ],
    roles: ['ADMIN'],
    permissions: [
      'menu:chat',
      'menu:kb',
      'menu:workflow:tasks',
      'kb:create',
      'kb:manage',
      'kb:delete',
      'wf:task:handle'
    ],
    allowedSkills: [],
    menus: [
      {
        id: 'm-chat',
        permCode: 'menu:chat',
        permName: '对话工作台',
        permType: 'MENU',
        parentCode: '',
        routePath: '/ai/chat',
        component: 'ChatView',
        linkType: 'INTERNAL',
        icon: 'ChatDotRound',
        visible: true,
        status: 'ACTIVE',
        sortOrder: 1,
        buttons: [],
        children: []
      },
      {
        id: 'm-kb',
        permCode: 'menu:kb',
        permName: '知识库管理',
        permType: 'MENU',
        parentCode: '',
        routePath: '/ai/kb',
        component: 'KbView',
        linkType: 'INTERNAL',
        icon: 'Collection',
        visible: true,
        status: 'ACTIVE',
        sortOrder: 2,
        buttons: ['kb:create', 'kb:manage', 'kb:delete'],
        children: []
      },
      {
        id: 'm-wf-tasks',
        permCode: 'menu:workflow:tasks',
        permName: '我的待办',
        permType: 'MENU',
        parentCode: '',
        routePath: '/workflow/tasks',
        component: 'WorkflowTasksView',
        linkType: 'INTERNAL',
        icon: 'Checked',
        visible: true,
        status: 'ACTIVE',
        sortOrder: 3,
        buttons: ['wf:task:handle'],
        children: []
      }
    ]
  }
}

async function setupAuthenticatedSession(page: Page) {
  await page.addInitScript(() => {
    window.localStorage.setItem('cudx_access_token', 'e2e-mock-access-token')
    window.localStorage.setItem('cudx_refresh_token', 'e2e-mock-refresh-token')
  })

  // 兜底拦截未显式指定的辅助 API（Playwright 路由按后注册优先匹配）
  await page.route('**/api/v1/**', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 0, message: 'OK', data: [] })
    })
  })

  await page.route('**/api/v1/auth/me', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 0, message: 'OK', data: buildMockProfile() })
    })
  })

  await page.route('**/api/v1/notify/**', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 0, message: 'OK', data: 0 })
    })
  })

  await page.route('**/api/v1/system/dicts/**', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 0, message: 'OK', data: {} })
    })
  })
}

test.describe('前端关键业务流程 E2E', () => {
  test('AI 对话工作台：加载会话与模型并完成 SSE 流式对话渲染', async ({ page }) => {
    await setupAuthenticatedSession(page)

    await page.route('**/api/v1/sessions', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          message: 'OK',
          data: [
            {
              id: 'sess-1',
              title: '历史研发咨询',
              model_definition_id: 'model-1',
              updated_at: '2026-12-24T10:00:00Z'
            }
          ]
        })
      })
    })
    await page.route('**/api/v1/sessions/*/messages', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 0, message: 'OK', data: [] })
      })
    })
    await page.route('**/api/v1/models**', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          message: 'OK',
          data: [
            {
              id: 'model-1',
              display_name: 'DeepSeek-V3',
              model_type: 'CHAT',
              enabled: true,
              is_default: true
            }
          ]
        })
      })
    })
    await page.route('**/api/v1/kb', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 0, message: 'OK', data: [] })
      })
    })
    await page.route('**/api/v1/skills**', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 0, message: 'OK', data: [] })
      })
    })
    await page.route('**/api/v1/agents/workspace**', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 0, message: 'OK', data: [] })
      })
    })

    let capturedStreamBody: Record<string, unknown> | null = null
    await page.route('**/api/v1/chat/stream', async (route) => {
      capturedStreamBody = route.request().postDataJSON() as Record<string, unknown>
      const sseBody = [
        'id: 1',
        'event: ack',
        'data: {"runId":"run-e2e-001","sessionId":"sess-1","userMessageId":"m-u-1","assistantMessageId":"m-a-1"}',
        '',
        'id: 2',
        'event: text_delta',
        'data: {"delta":"您好，这是来自 E2E 流式回复的"}',
        '',
        'id: 3',
        'event: text_delta',
        'data: {"delta":"完整答案。"}',
        '',
        'id: 4',
        'event: done',
        'data: {"runId":"run-e2e-001","status":"DONE","tokenUsage":{"promptTokens":12,"completionTokens":18,"cachedTokens":0}}',
        '',
        ''
      ].join('\n')

      await route.fulfill({
        status: 200,
        headers: {
          'Content-Type': 'text/event-stream; charset=utf-8',
          'Cache-Control': 'no-cache'
        },
        body: sseBody
      })
    })

    await page.goto('/ai/chat')

    await expect(page.getByText('历史研发咨询')).toBeVisible()
    const input = page.locator('textarea').first()
    await expect(input).toBeVisible()
    await input.fill('帮我总结今日发布计划')
    await input.press('Enter')

    await expect(page.getByText('帮我总结今日发布计划')).toBeVisible()
    await expect(page.getByText('您好，这是来自 E2E 流式回复的完整答案。')).toBeVisible()
    expect(capturedStreamBody?.message).toBe('帮我总结今日发布计划')
  })

  test('知识库管理：展示知识库列表并完成新建知识库表单提交', async ({ page }) => {
    await setupAuthenticatedSession(page)

    const kbList = [
      {
        id: 'kb-existing-1',
        name: '企业研发规范库',
        description: '前后端工程规范与架构文档',
        chunk_strategy: 'RECURSIVE',
        chunk_size: 800,
        chunk_overlap: 120,
        doc_count: 5,
        total_chunks: 128,
        created_at: '2026-12-20T09:00:00Z'
      }
    ]
    let createdPayload: Record<string, unknown> | null = null

    await page.route('**/api/v1/models**', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 0, message: 'OK', data: [] })
      })
    })
    await page.route('**/api/v1/rag/capabilities', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 0, message: 'OK', data: {} })
      })
    })
    await page.route('**/api/v1/kb/*/docs/page**', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          message: 'OK',
          data: { records: [], total: 0, pageNum: 1, pageSize: 10 }
        })
      })
    })
    await page.route('**/api/v1/kb', async (route) => {
      if (route.request().method() === 'POST') {
        createdPayload = route.request().postDataJSON() as Record<string, unknown>
        const newKb = {
          id: 'kb-new-2',
          name: String(createdPayload.name || ''),
          description: String(createdPayload.description || ''),
          chunk_strategy: 'RECURSIVE',
          chunk_size: 800,
          chunk_overlap: 120,
          doc_count: 0,
          total_chunks: 0,
          created_at: '2026-12-24T12:00:00Z'
        }
        kbList.unshift(newKb)
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 0, message: 'OK', data: { id: newKb.id } })
        })
        return
      }
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 0, message: 'OK', data: kbList })
      })
    })

    await page.goto('/ai/kb')

    await expect(page.getByText('企业研发规范库').first()).toBeVisible()
    await page.getByRole('button', { name: /新建知识库/ }).click()

    const dialog = page.getByRole('dialog', { name: '新建知识库' })
    await expect(dialog).toBeVisible()
    await dialog.getByPlaceholder('如 产品文档 / 技术规范').fill('财务报销制度库')
    await dialog.getByPlaceholder('可选，简要说明知识库用途').fill('差旅与日常报销规则')
    await dialog.getByRole('button', { name: '创建' }).click()

    await expect(page.getByText('财务报销制度库').first()).toBeVisible()
    expect(createdPayload?.name).toBe('财务报销制度库')
    expect(createdPayload?.description).toBe('差旅与日常报销规则')
  })

  test('工作流我的待办：渲染待审批任务并切换我发起的与抄送我的页签', async ({ page }) => {
    await setupAuthenticatedSession(page)

    await page.route('**/api/v1/workflow/tasks/my**', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          message: 'OK',
          data: {
            records: [
              {
                id: 'task-1',
                instanceId: 'inst-1',
                instanceTitle: 'Q4 云资源扩容审批',
                flowName: '资源采购审批流',
                nodeName: '架构师审核',
                starterName: '张三',
                status: 'PENDING',
                createdAt: '2026-12-24T08:30:00Z'
              }
            ],
            total: 1,
            pageNum: 1,
            pageSize: 10
          }
        })
      })
    })
    await page.route('**/api/v1/workflow/instances/my**', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          message: 'OK',
          data: {
            records: [
              {
                id: 'inst-started-1',
                title: '年假调休申请',
                flowName: '请假审批流',
                status: 'WAITING_HUMAN',
                startedAt: '2026-12-23T09:00:00Z'
              }
            ],
            total: 1,
            pageNum: 1,
            pageSize: 10
          }
        })
      })
    })
    await page.route('**/api/v1/workflow/cc/my**', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          message: 'OK',
          data: {
            records: [
              {
                id: 'cc-1',
                instanceId: 'inst-cc-1',
                instanceTitle: '年度预算归档抄送',
                flowName: '预算审批流',
                isRead: false,
                createdAt: '2026-12-24T07:00:00Z'
              }
            ],
            total: 1,
            pageNum: 1,
            pageSize: 10
          }
        })
      })
    })

    await page.goto('/workflow/tasks')

    await expect(page.getByText('Q4 云资源扩容审批')).toBeVisible()
    await expect(page.getByRole('button', { name: '审批办理' })).toBeVisible()

    await page.getByRole('tab', { name: '我发起的' }).click()
    await expect(page.getByText('年假调休申请')).toBeVisible()

    await page.getByRole('tab', { name: '抄送我的' }).click()
    await expect(page.getByText('年度预算归档抄送')).toBeVisible()
  })

  test('顶栏多组织切换：切换激活组织触发 switch-org 并刷新顶部组织名称', async ({ page }) => {
    await setupAuthenticatedSession(page)

    let switchTargetOrgId = ''
    let currentOrgId = 'org-rd'
    let currentOrgName = '研发中心'

    await page.route('**/api/v1/auth/me', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          message: 'OK',
          data: buildMockProfile(currentOrgId, currentOrgName)
        })
      })
    })
    await page.route('**/api/v1/auth/switch-org', async (route) => {
      const body = route.request().postDataJSON() as { targetOrgId?: string }
      switchTargetOrgId = body.targetOrgId || ''
      currentOrgId = 'org-fin'
      currentOrgName = '财务中心'
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          message: 'OK',
          data: {
            accessToken: 'e2e-switched-token',
            refreshToken: 'e2e-switched-refresh',
            expiresIn: 3600,
            user: buildMockProfile('org-fin', '财务中心')
          }
        })
      })
    })
    await page.route('**/api/v1/workflow/tasks/my**', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          message: 'OK',
          data: { records: [], total: 0, pageNum: 1, pageSize: 10 }
        })
      })
    })

    await page.goto('/workflow/tasks')

    await expect(page.getByText('研发中心').first()).toBeVisible()
    await page.getByText('研发中心').first().click()
    await Promise.all([
      page.waitForResponse((res) => res.url().includes('/api/v1/auth/switch-org') && res.status() === 200),
      page.getByRole('menuitem', { name: /财务中心/ }).click()
    ])

    await expect(page.getByText('财务中心').first()).toBeVisible()
    expect(switchTargetOrgId).toBe('org-fin')
  })
})
