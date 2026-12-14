export * from '../utils/http'
export * from './auth'
export * from './chat'
export * from './kb'
export * from './model'
export * from './skills'
export * from './system'

import { authApi } from './auth'
import { chatApi } from './chat'
import { kbApi } from './kb'
import { modelApi } from './model'
import { skillsApi } from './skills'
import { systemApi } from './system'

export const api = {
  ...authApi,
  ...systemApi,
  ...modelApi,
  ...chatApi,
  ...kbApi,
  ...skillsApi
}
