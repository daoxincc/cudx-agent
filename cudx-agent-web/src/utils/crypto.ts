import axios from 'axios'
import { logWarn } from './errorLog'

/** 前端声明待加密 JSON 字段路径列表的请求头（逗号分隔，支持点号嵌套路径）。 */
export const ENCRYPT_FIELDS_HEADER = 'X-Encrypt-Fields'

/** 前端加密时使用的网关公钥 ID 请求头。 */
export const ENCRYPT_KEY_ID_HEADER = 'X-Encrypt-Key-Id'

/** 前端加密算法标识请求头。 */
export const ENCRYPT_ALG_HEADER = 'X-Encrypt-Alg'

/** 网关提示公钥失效/不匹配的响应头。 */
export const CRYPTO_KEY_INVALID_HEADER = 'x-crypto-key-invalid'

export const ALG_RSA_OAEP_256 = 'RSA-OAEP-256'
export const CIPHER_PREFIX = 'ENC:'
export const CIPHER_PREFIX_RSA = 'ENC:RSA:'
export const CIPHER_PREFIX_HYBRID = 'ENC:HYBRID:'

/** RSA-2048 OAEP-SHA256 单块最大明文字节数为 190（256 - 2*32 - 2）。 */
const RSA_OAEP_256_MAX_BYTES = 190
const PUBLIC_KEY_ENDPOINT = '/api/v1/crypto/public-key'

interface PublicKeyApiPayload {
  kid: string
  algorithm: string
  publicKey: string
  publicKeyPem: string
}

interface CachedPublicKey {
  kid: string
  algorithm: string
  cryptoKey: CryptoKey
}

let cachedPublicKey: CachedPublicKey | null = null
let activeKeyPromise: Promise<CachedPublicKey> | null = null

const textEncoder = new TextEncoder()

/**
 * 便捷构造带 {@code X-Encrypt-Fields} 自定义头的请求头对象。
 */
export function withEncryptFields(
  fields: string | string[],
  extraHeaders?: Record<string, string>
): Record<string, string> {
  const value = Array.isArray(fields) ? fields.filter(Boolean).join(',') : fields
  return {
    ...extraHeaders,
    [ENCRYPT_FIELDS_HEADER]: value
  }
}

/**
 * 清除本地缓存的网关传输加密公钥（用于密钥轮换或网关重启后重新拉取）。
 */
export function invalidatePublicKeyCache() {
  cachedPublicKey = null
  activeKeyPromise = null
}

function base64ToBytes(base64: string): Uint8Array<ArrayBuffer> {
  const binary = atob(base64.replace(/\s+/g, ''))
  const buffer = new ArrayBuffer(binary.length)
  const bytes = new Uint8Array(buffer)
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i)
  }
  return bytes
}

function bytesToBase64(bytes: Uint8Array): string {
  let binary = ''
  const chunkSize = 0x8000
  for (let i = 0; i < bytes.length; i += chunkSize) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunkSize))
  }
  return btoa(binary)
}

function ensureSubtleCrypto(): SubtleCrypto {
  const subtle = globalThis.crypto?.subtle
  if (!subtle) {
    throw new Error('当前浏览器环境不支持 Web Crypto API，请在 HTTPS 或 localhost 环境下访问')
  }
  return subtle
}

/**
 * 单飞拉取并缓存网关 RSA-2048 传输加密公钥。
 */
export async function getGatewayPublicKey(): Promise<CachedPublicKey> {
  if (cachedPublicKey) {
    return cachedPublicKey
  }
  if (!activeKeyPromise) {
    activeKeyPromise = (async () => {
      try {
        const res = await axios.get<{ code: number; message: string; data: PublicKeyApiPayload }>(
          PUBLIC_KEY_ENDPOINT,
          { timeout: 10_000 }
        )
        const payload = res.data?.data
        if (!payload?.publicKey || !payload?.kid) {
          throw new Error(res.data?.message || '获取网关传输加密公钥失败')
        }
        const subtle = ensureSubtleCrypto()
        const spkiBytes = base64ToBytes(payload.publicKey)
        const cryptoKey = await subtle.importKey(
          'spki',
          spkiBytes,
          { name: 'RSA-OAEP', hash: 'SHA-256' },
          false,
          ['encrypt']
        )
        cachedPublicKey = {
          kid: payload.kid,
          algorithm: payload.algorithm || ALG_RSA_OAEP_256,
          cryptoKey
        }
        return cachedPublicKey
      } finally {
        activeKeyPromise = null
      }
    })()
  }
  return activeKeyPromise
}

/**
 * 使用网关 RSA-2048 公钥加密单个字符串（短文本直走 RSA-OAEP-256，超长文本自动升级为 RSA-OAEP + AES-256-GCM 混合加密）。
 */
export async function encryptFieldValue(
  plaintext: string,
  keyInfo?: CachedPublicKey
): Promise<{ cipherText: string; kid: string; algorithm: string }> {
  const activeKey = keyInfo || (await getGatewayPublicKey())
  const subtle = ensureSubtleCrypto()
  const plainBytes = textEncoder.encode(plaintext)

  if (plainBytes.byteLength <= RSA_OAEP_256_MAX_BYTES) {
    const encrypted = await subtle.encrypt({ name: 'RSA-OAEP' }, activeKey.cryptoKey, plainBytes)
    return {
      cipherText: `${CIPHER_PREFIX_RSA}${bytesToBase64(new Uint8Array(encrypted))}`,
      kid: activeKey.kid,
      algorithm: activeKey.algorithm
    }
  }

  // 超长字段混合加密：随机 AES-256-GCM 加密明文 + RSA-OAEP-256 加密 AES 密钥
  const aesKey = await subtle.generateKey({ name: 'AES-GCM', length: 256 }, true, ['encrypt'])
  const iv = globalThis.crypto.getRandomValues(new Uint8Array(12))
  const aesCipher = await subtle.encrypt({ name: 'AES-GCM', iv }, aesKey, plainBytes)
  const rawAesKey = await subtle.exportKey('raw', aesKey)
  const encryptedAesKey = await subtle.encrypt({ name: 'RSA-OAEP' }, activeKey.cryptoKey, rawAesKey)

  return {
    cipherText: `${CIPHER_PREFIX_HYBRID}${bytesToBase64(new Uint8Array(encryptedAesKey))}.${bytesToBase64(iv)}.${bytesToBase64(new Uint8Array(aesCipher))}`,
    kid: activeKey.kid,
    algorithm: activeKey.algorithm
  }
}

export interface EncryptPayloadResult {
  data: unknown
  encryptedCount: number
  kid?: string
  algorithm?: string
}

/**
 * 解析逗号分隔的字段路径列表（如 {@code oldPassword,newPassword} 或 {@code credentials.apiKey}）。
 */
export function parseEncryptFieldPaths(headerValue: string): string[] {
  return Array.from(
    new Set(
      headerValue
        .split(',')
        .map((item) => item.trim())
        .filter(Boolean)
    )
  )
}

/**
 * 对 JSON 对象或 JSON 字符串中指定路径的非空明文字段进行自动加密，不修改入参原始对象。
 */
export async function encryptJsonPayloadFields(
  payload: unknown,
  fieldPaths: string[]
): Promise<EncryptPayloadResult> {
  if (payload == null || fieldPaths.length === 0) {
    return { data: payload, encryptedCount: 0 }
  }

  const isStringPayload = typeof payload === 'string'
  let cloned: unknown
  if (isStringPayload) {
    try {
      cloned = JSON.parse(payload)
    } catch (err: unknown) {
      logWarn('Crypto', '解析待加密 JSON 字符串失败，已跳过字段加密', err)
      return { data: payload, encryptedCount: 0 }
    }
  } else if (typeof payload === 'object' && !(payload instanceof FormData) && !(payload instanceof Blob)) {
    cloned = JSON.parse(JSON.stringify(payload))
  } else {
    return { data: payload, encryptedCount: 0 }
  }

  if (!cloned || typeof cloned !== 'object' || Array.isArray(cloned)) {
    return { data: payload, encryptedCount: 0 }
  }

  let keyInfo: CachedPublicKey | null = null
  let encryptedCount = 0

  for (const path of fieldPaths) {
    const segments = path.split('.')
    let cursor: Record<string, unknown> | null = cloned as Record<string, unknown>
    for (let i = 0; i < segments.length - 1; i++) {
      const next = cursor?.[segments[i]]
      if (next && typeof next === 'object' && !Array.isArray(next)) {
        cursor = next as Record<string, unknown>
      } else {
        cursor = null
        break
      }
    }
    if (!cursor) {
      continue
    }
    const leafKey = segments[segments.length - 1]
    const rawValue = cursor[leafKey]
    if (typeof rawValue !== 'string' || rawValue.length === 0 || rawValue.startsWith(CIPHER_PREFIX)) {
      continue
    }
    if (!keyInfo) {
      keyInfo = await getGatewayPublicKey()
    }
    const { cipherText } = await encryptFieldValue(rawValue, keyInfo)
    cursor[leafKey] = cipherText
    encryptedCount += 1
  }

  return {
    data: isStringPayload ? JSON.stringify(cloned) : cloned,
    encryptedCount,
    kid: keyInfo?.kid,
    algorithm: keyInfo?.algorithm
  }
}
