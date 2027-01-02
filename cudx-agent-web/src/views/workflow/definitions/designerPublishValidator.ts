import type { Edge } from '@xyflow/vue'
import type { WorkflowConditionBranch, WorkflowNodeType } from '@/api/workflow'
import {
  hasInvalidFormPath,
  isSupportedConditionOperator,
  validateConditionFormFieldReferences,
  validateFormSchemaFields,
  type FormSchemaV2
} from '@/utils/workflowForm'
import { getReturnTargetIds } from '@/utils/workflowReturn'
import type { DesignerTranslator } from './designerGraphCodec'
import type { WorkflowFlowNode } from './flowTypes'

/** 发布前置校验未通过时返回的定位与提示信息 */
export interface DesignerPublishValidationIssue {
  message: string
  switchToMode?: 'flow' | 'form'
  focusNodeId?: string
  focusRightTab?: 'node' | 'perm'
}

function getEffectiveNodeData(node: WorkflowFlowNode, selectedNode: WorkflowFlowNode | null) {
  return selectedNode && selectedNode.id === node.id ? selectedNode.data : node.data
}

function validateConditionNode(
  nodeId: string,
  nodeDisplay: string,
  branches: WorkflowConditionBranch[],
  t: DesignerTranslator
): DesignerPublishValidationIssue | null {
  if (branches.length === 0) {
    return {
      // 条件分支节点「{node}」至少需要配置一条条件分支与默认分支
      message: t('workflow.definitions.conditionBranchesRequired', { node: nodeDisplay }),
      focusNodeId: nodeId,
      focusRightTab: 'node'
    }
  }

  let defaultCount = 0
  for (let i = 0; i < branches.length; i += 1) {
    const branch = branches[i]
    const branchId = (branch?.id || '').trim()
    if (!branchId) {
      return {
        // 条件分支节点「{node}」的第 {index} 条分支缺少有效的分支标识，请修正后再发布
        message: t('workflow.definitions.conditionBranchIdRequired', {
          node: nodeDisplay,
          index: i + 1
        }),
        focusNodeId: nodeId,
        focusRightTab: 'node'
      }
    }
    if (branch.isDefault) {
      defaultCount += 1
      if (defaultCount > 1) {
        return {
          // 条件分支节点「{node}」只能配置一个默认分支
          message: t('workflow.definitions.conditionDefaultBranchDuplicate', { node: nodeDisplay }),
          focusNodeId: nodeId,
          focusRightTab: 'node'
        }
      }
      continue
    }

    const branchLabel = (branch.label || '').trim() || branchId
    const expr = typeof branch.expression === 'string' ? branch.expression.trim() : ''
    if (!expr) {
      return {
        // 条件分支节点「{node}」的分支「{branch}」缺少变量路径，请补充后再发布
        message: t('workflow.definitions.conditionExprRequired', {
          node: nodeDisplay,
          branch: branchLabel
        }),
        focusNodeId: nodeId,
        focusRightTab: 'node'
      }
    }
    if (hasInvalidFormPath(expr)) {
      return {
        // 条件变量路径格式错误，请检查模板括号、空段和段首尾空白
        message: t('workflow.definitions.invalidPath', { node: nodeDisplay, branch: branchLabel }),
        focusNodeId: nodeId,
        focusRightTab: 'node'
      }
    }
    const rawOp = typeof branch.operator === 'string' ? branch.operator.trim() : ''
    if (!isSupportedConditionOperator(rawOp)) {
      return {
        // 条件分支节点「{node}」的分支「{branch}」使用了不支持的运算符「{operator}」，请修正后再发布
        message: t('workflow.definitions.conditionOperatorUnsupported', {
          node: nodeDisplay,
          branch: branchLabel,
          operator: rawOp
        }),
        focusNodeId: nodeId,
        focusRightTab: 'node'
      }
    }
    const op = (rawOp || 'EQ').toUpperCase()
    if (op !== 'EMPTY' && op !== 'NOT_EMPTY' && !(branch.value ?? '').trim()) {
      return {
        // 条件分支节点「{node}」的分支「{branch}」使用运算符「{operator}」时必须填写比较值
        message: t('workflow.definitions.conditionValueRequired', {
          node: nodeDisplay,
          branch: branchLabel,
          operator: op
        }),
        focusNodeId: nodeId,
        focusRightTab: 'node'
      }
    }
  }

  if (defaultCount === 0) {
    return {
      // 条件分支节点「{node}」必须配置一个默认分支作为未命中兜底
      message: t('workflow.definitions.conditionDefaultBranchRequired', { node: nodeDisplay }),
      focusNodeId: nodeId,
      focusRightTab: 'node'
    }
  }

  return null
}

/**
 * 校验流程画布（条件分支、审批配置、驳回目标）与表单 Schema 在发布前是否合法。
 */
export function validateDesignerBeforePublish(params: {
  nodes: WorkflowFlowNode[]
  edges: Edge[]
  selectedNode: WorkflowFlowNode | null
  formSchema: FormSchemaV2
  t: DesignerTranslator
}): DesignerPublishValidationIssue | null {
  const { nodes, edges, selectedNode, formSchema, t } = params

  const graphNodes = nodes.map((node) => {
    const data = getEffectiveNodeData(node, selectedNode)
    return { id: node.id, type: data.nodeType as WorkflowNodeType, config: data.config ?? {} }
  })

  for (const n of nodes) {
    const effectiveData = getEffectiveNodeData(n, selectedNode)
    if (effectiveData?.nodeType === 'CONDITION') {
      const branches = Array.isArray(effectiveData?.config?.branches)
        ? (effectiveData.config.branches as WorkflowConditionBranch[])
        : []
      const issue = validateConditionNode(n.id, effectiveData.label || n.id, branches, t)
      if (issue) return issue
      continue
    }

    if (effectiveData?.nodeType !== 'APPROVAL') continue

    const { timeoutHours, remindHours, approvalMode, passRatio } = effectiveData.config ?? {}
    const invalidHours = [timeoutHours, remindHours].some(
      (value) => value != null && (!Number.isInteger(Number(value)) || Number(value) < 0)
    )
    const invalidRatio =
      approvalMode === 'ALL' &&
      passRatio != null &&
      (!Number.isInteger(Number(passRatio)) || Number(passRatio) < 1 || Number(passRatio) > 100)
    if (invalidHours || invalidRatio) {
      return {
        // 审批时长须为非负整数小时，会签比例须为 1 至 100 的整数
        message: t('workflow.definitions.approvalNumbersInvalid', {
          name: effectiveData.label || n.id
        }),
        focusNodeId: n.id,
        focusRightTab: 'node'
      }
    }

    const strategy = effectiveData?.config?.rejectStrategy
    const ancestors = getReturnTargetIds(n.id, graphNodes, edges)
    if (strategy === 'SPECIFIC') {
      const tid = effectiveData.config.rejectTargetNodeId
      if (!tid || !ancestors.has(tid)) {
        return {
          // 审批节点「{name}」配置了“驳回到指定节点”，请选择有效的上游目标节点
          message: t('workflow.definitions.rejectSpecificInvalid', {
            name: effectiveData.label || n.id
          }),
          focusNodeId: n.id,
          focusRightTab: 'node'
        }
      }
    } else if (
      strategy === 'USER_SELECT' &&
      Array.isArray(effectiveData?.config?.rejectSelectableNodeIds)
    ) {
      const invalid = (effectiveData.config.rejectSelectableNodeIds as string[]).filter(
        (id) => !ancestors.has(id)
      )
      if (invalid.length > 0) {
        return {
          // 审批节点「{name}」的允许驳回范围包含无法重新汇聚的节点或非上游节点，请重新确认
          message: t('workflow.definitions.rejectSelectableInvalid', {
            name: effectiveData.label || n.id
          }),
          focusNodeId: n.id,
          focusRightTab: 'node'
        }
      }
    }
  }

  const formFieldErr = validateFormSchemaFields(formSchema)
  if (formFieldErr) {
    return {
      message: formFieldErr.message,
      switchToMode: 'form'
    }
  }

  const effectiveFlowNodes = nodes.map((n) => ({
    id: n.id,
    data: getEffectiveNodeData(n, selectedNode)
  }))
  const missingConditionFieldRef = validateConditionFormFieldReferences(effectiveFlowNodes, formSchema)
  if (missingConditionFieldRef) {
    return {
      // 条件分支节点「{node}」的分支「{branch}」引用了不存在的表单字段「{field}」，请同步修改条件表达式或表单字段后再发布
      message: t('workflow.definitions.conditionFormFieldMissing', {
        node: missingConditionFieldRef.nodeName,
        branch: missingConditionFieldRef.branchLabel,
        field: missingConditionFieldRef.fieldKey
      }),
      switchToMode: 'flow',
      focusNodeId: missingConditionFieldRef.nodeId,
      focusRightTab: 'node'
    }
  }

  return null
}
