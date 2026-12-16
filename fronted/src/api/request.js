export class ApiError extends Error {
  constructor(status, message, code) {
    super(message)
    this.status = status
    this.code = code ?? status
  }
}

const fallback = {
  400: '请检查输入后重试。',
  401: '请重新登录。',
  403: '当前账号没有权限，或请求已失效。',
  404: '内容已变更，请刷新页面。',
  413: '上传的文件过大。',
  500: '服务器开小差了，请稍后重试。',
  503: '服务暂时不可用，请稍后重试。',
}

export async function request(path, { method = 'GET', body } = {}) {
  const headers = { Accept: 'application/json' }
  if (method !== 'GET') {
    const csrf = await request('/api/auth/csrf')
    headers[csrf.headerName] = csrf.token
    if (body !== undefined && !(body instanceof FormData)) {
      headers['Content-Type'] = 'application/json'
      body = JSON.stringify(body)
    }
  }

  const response = await fetch(path, { method, headers, body, cache: 'no-store' })
  if (response.status === 204) {
    return null
  }
  const payload = await response.json().catch(() => null)
  // 后端统一返回 { code, message, data }，成功时只把 data 交给调用方。
  const result = payload && typeof payload === 'object' && 'code' in payload ? payload : null
  if (!response.ok || (result && (result.code < 200 || result.code >= 300))) {
    throw new ApiError(
      response.status,
      result?.message ?? fallback[response.status] ?? '操作失败，请稍后重试。',
      result?.code,
    )
  }
  return result ? result.data : payload
}

export function post(path, body) {
  return request(path, { method: 'POST', body })
}
