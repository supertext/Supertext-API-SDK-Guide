import { SupertextError } from './errors.js'

export { retryDelayMs } from '../v1/auth.js'

/**
 * The `Authorization` header value for an API key as an administrator pasted it
 * (spec/v2/auth-header.json): trimmed, a pasted `Bearer ` stripped, exactly one sent.
 */
export function authHeader(apiKey: string): string {
  const key = trimAscii(trimAscii(apiKey ?? '').replace(/^Bearer(?:[ \t\n\r\f]+|$)/i, ''))
  if (key === '') throw new SupertextError('missing_api_key')
  return `Bearer ${key}`
}

export const trimAscii = (text: string): string => text.replace(/^[ \t\n\r\f]+|[ \t\n\r\f]+$/g, '')
