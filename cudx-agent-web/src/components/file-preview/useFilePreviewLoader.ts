import { nextTick, onBeforeUnmount, ref, shallowRef, type Ref } from 'vue'
import { fileApi } from '@/api/file'
import { i18n } from '@/locales'
import { isAbortError } from '@/utils/http'
import {
  buildTabularSheet,
  formatFileBytes,
  formatJsonPretty,
  MAX_TABLE_PREVIEW_ROWS,
  MAX_TEXT_PREVIEW_CHARS,
  parseCsvMatrix,
  PREVIEW_SIZE_LIMITS,
  resolveFilePreviewKind,
  type FilePreviewKind,
  type FilePreviewTarget,
  type TabularPreviewSheet
} from '@/utils/filePreview'

interface UseFilePreviewLoaderOptions {
  target: Ref<FilePreviewTarget | null>
  getDocxContainer: () => HTMLElement | null
}

/**
 * 封装文件在线预览的异步加载、请求取消、Blob URL 生命周期与多格式内容解析状态。
 */
export function useFilePreviewLoader(options: UseFilePreviewLoaderOptions) {
  const { target, getDocxContainer } = options
  const t = i18n.global.t

  const loading = shallowRef(false)
  const errorMessage = shallowRef('')
  const oversizedReason = shallowRef('')
  const previewKind = shallowRef<FilePreviewKind>('unsupported')
  const blobUrl = shallowRef('')
  const textContent = shallowRef('')
  const textTruncated = shallowRef(false)
  const jsonInvalid = shallowRef(false)
  const markdownMode = shallowRef<'render' | 'source'>('render')
  const csvMode = shallowRef<'table' | 'source'>('table')
  const sheets = ref<TabularPreviewSheet[]>([])
  const activeSheet = shallowRef('')

  let activeAbortController: AbortController | null = null
  let requestSeq = 0

  function revokeBlobUrl() {
    if (blobUrl.value) {
      URL.revokeObjectURL(blobUrl.value)
      blobUrl.value = ''
    }
  }

  function abortActiveRequest() {
    if (activeAbortController) {
      activeAbortController.abort()
      activeAbortController = null
    }
  }

  function resetPreviewContent() {
    abortActiveRequest()
    revokeBlobUrl()
    errorMessage.value = ''
    oversizedReason.value = ''
    textContent.value = ''
    textTruncated.value = false
    jsonInvalid.value = false
    sheets.value = []
    activeSheet.value = ''
    markdownMode.value = 'render'
    csvMode.value = 'table'
    const docxHost = getDocxContainer()
    if (docxHost) {
      docxHost.innerHTML = ''
    }
  }

  function invalidateAndReset() {
    requestSeq++
    resetPreviewContent()
  }

  async function loadPreview() {
    const current = target.value
    if (!current) return

    resetPreviewContent()
    const seq = ++requestSeq
    const kind = resolveFilePreviewKind(current.fileName, current.contentType, current.extension)
    previewKind.value = kind

    if (kind === 'unsupported') {
      return
    }

    const limit = PREVIEW_SIZE_LIMITS[kind]
    if (current.sizeBytes && current.sizeBytes > limit) {
      // 当前文件体积为 {size}，超过在线预览上限（{limit}），请直接下载到本地查看。
      oversizedReason.value = t('components.filePreview.oversizedReason', {
        size: formatFileBytes(current.sizeBytes),
        limit: formatFileBytes(limit)
      })
      return
    }

    loading.value = true
    const controller = new AbortController()
    activeAbortController = controller

    try {
      const { blob, contentType } = await fileApi.fetchPreviewBlob(current.fileId, controller.signal)
      if (seq !== requestSeq) return

      const finalKind = resolveFilePreviewKind(
        current.fileName,
        contentType || current.contentType,
        current.extension
      )
      previewKind.value = finalKind

      if (finalKind === 'unsupported') {
        return
      }

      if (finalKind === 'image' || finalKind === 'pdf' || finalKind === 'audio' || finalKind === 'video') {
        const typedBlob =
          finalKind === 'pdf' && blob.type !== 'application/pdf'
            ? new Blob([blob], { type: 'application/pdf' })
            : blob
        blobUrl.value = URL.createObjectURL(typedBlob)
        return
      }

      if (finalKind === 'docx') {
        const { renderAsync } = await import('docx-preview')
        if (seq !== requestSeq) return
        // 先关闭 loading 确保 DOM 容器已挂载
        loading.value = false
        await nextTick()
        const docxHost = getDocxContainer()
        if (seq !== requestSeq || !docxHost) return
        docxHost.innerHTML = ''
        await renderAsync(blob, docxHost, undefined, {
          inWrapper: true,
          ignoreWidth: false,
          ignoreHeight: false,
          breakPages: true,
          useBase64URL: true
        })
        return
      }

      if (finalKind === 'xlsx') {
        const { default: readXlsxFile } = await import('read-excel-file/browser')
        if (seq !== requestSeq) return
        const parsedSheets = await readXlsxFile(blob)
        if (seq !== requestSeq) return
        const built = parsedSheets.map((item, index) =>
          buildTabularSheet(item.sheet || `Sheet ${index + 1}`, item.data, MAX_TABLE_PREVIEW_ROWS)
        )
        sheets.value = built
        activeSheet.value = built[0]?.name || ''
        return
      }

      const rawText = await blob.text()
      if (seq !== requestSeq) return

      if (finalKind === 'csv') {
        const clipped = rawText.length > MAX_TEXT_PREVIEW_CHARS
        textTruncated.value = clipped
        textContent.value = clipped ? rawText.slice(0, MAX_TEXT_PREVIEW_CHARS) : rawText
        const matrix = parseCsvMatrix(rawText)
        // CSV 数据
        const csvSheet = buildTabularSheet(
          t('components.filePreview.csvSheetName'),
          matrix,
          MAX_TABLE_PREVIEW_ROWS
        )
        sheets.value = [csvSheet]
        activeSheet.value = csvSheet.name
        return
      }

      if (finalKind === 'json') {
        const clipped = rawText.length > MAX_TEXT_PREVIEW_CHARS
        textTruncated.value = clipped
        if (clipped) {
          textContent.value = rawText.slice(0, MAX_TEXT_PREVIEW_CHARS)
        } else {
          const res = formatJsonPretty(rawText)
          textContent.value = res.formatted
          jsonInvalid.value = !res.valid
        }
        return
      }

      // markdown / text
      const clipped = rawText.length > MAX_TEXT_PREVIEW_CHARS
      textTruncated.value = clipped
      textContent.value = clipped ? rawText.slice(0, MAX_TEXT_PREVIEW_CHARS) : rawText
    } catch (err: unknown) {
      if (seq !== requestSeq || isAbortError(err)) return
      // 加载文件预览失败，请稍后重试
      errorMessage.value =
        err instanceof Error && err.message ? err.message : t('components.filePreview.loadFailed')
    } finally {
      if (seq === requestSeq) {
        loading.value = false
      }
    }
  }

  onBeforeUnmount(() => {
    invalidateAndReset()
  })

  return {
    loading,
    errorMessage,
    oversizedReason,
    previewKind,
    blobUrl,
    textContent,
    textTruncated,
    jsonInvalid,
    markdownMode,
    csvMode,
    sheets,
    activeSheet,
    loadPreview,
    invalidateAndReset
  }
}
