import menu from './menu'
import dict from './dict'
import user from './user'
import role from './role'
import org from './org'
import file from './file'
import integration from './integration'
import integrationLogs from './integrationLogs'

export default {
  i18nSectionTitle: 'Localized Labels (Optional)',
  i18nSectionHint: 'Falls back to default label when blank; takes effect immediately after switching language',
  i18nPlaceholder: 'Enter {lang} display label',
  menu,
  dict,
  user,
  role,
  org,
  file,
  integration,
  integrationLogs
} as const
