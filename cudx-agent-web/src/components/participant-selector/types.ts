export type ParticipantType = 'USER' | 'ROLE' | 'ORG' | 'STARTER' | 'FORM_USER'
export type OrgResolveMode = 'MEMBERS' | 'LEADER'
export type StarterRuleType = 'SELF' | 'DEPT_LEADER' | 'UPPER_LEADER' | 'DEPT_MEMBERS'

export interface FormUserFieldOption {
  field: string
  label: string
}

export interface ParticipantItem {
  type: ParticipantType
  id: string
  name: string
  extra?: {
    username?: string
    orgMode?: OrgResolveMode
    level?: number
    escalateIfStarter?: boolean
  }
}

export function participantItemKey(item: Pick<ParticipantItem, 'type' | 'id' | 'extra'>): string {
  if (item.type === 'ORG') {
    return `ORG:${item.id}:${item.extra?.orgMode || 'MEMBERS'}`
  }
  if (item.type === 'STARTER' && item.id === 'UPPER_LEADER') {
    return `STARTER:UPPER_LEADER:${item.extra?.level || 1}`
  }
  return `${item.type}:${item.id}`
}

export function formatParticipantLabel(item: ParticipantItem): string {
  if (item.type === 'ROLE') return `角色：${item.name}`
  if (item.type === 'ORG') {
    const suffix = item.extra?.orgMode === 'LEADER' ? '负责人' : '全员'
    return `组织：${item.name}（${suffix}）`
  }
  if (item.type === 'STARTER') {
    const escalateSuffix = item.extra?.escalateIfStarter ? '·顺延' : ''
    if (item.id === 'UPPER_LEADER') {
      const lv = item.extra?.level || 1
      return `发起人第${lv}级上级负责人${escalateSuffix}`
    }
    if (item.id === 'DEPT_LEADER') {
      return `发起人部门负责人${escalateSuffix}`
    }
    if (item.id === 'DEPT_MEMBERS') return '发起人同部门成员'
    return '发起人本人'
  }
  if (item.type === 'FORM_USER') {
    return `表单人员：${item.name}`
  }
  return item.name
}

export function participantTagType(
  type: ParticipantType
): 'primary' | 'warning' | 'success' | 'danger' | 'info' {
  if (type === 'ROLE') return 'warning'
  if (type === 'ORG') return 'success'
  if (type === 'STARTER') return 'danger'
  if (type === 'FORM_USER') return 'info'
  return 'primary'
}
