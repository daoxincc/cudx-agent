import menu from './menu'
import dict from './dict'
import user from './user'
import role from './role'
import org from './org'
import file from './file'
import integration from './integration'
import integrationLogs from './integrationLogs'

export default {
  i18nSectionTitle: '多语言译文配置（可选）',
  i18nSectionHint: '留空时将自动回退至默认名称；切换界面语言后实时生效',
  i18nPlaceholder: '请输入 {lang} 展示名称',
  menu,
  dict,
  user,
  role,
  org,
  file,
  integration,
  integrationLogs
} as const
