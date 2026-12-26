import 'vue-i18n'
import type { AppMessageSchema } from './schema'

declare module 'vue-i18n' {
  // 扩展 vue-i18n 默认消息类型，使全站 t('...') 具备 IDE 自动补全与键名拼写检查
  // eslint-disable-next-line @typescript-eslint/no-empty-object-type
  export interface DefineLocaleMessage extends AppMessageSchema {}
}
