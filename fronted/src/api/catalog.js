import { request } from './request'

export function getCatalog(filters) {
  const params = new URLSearchParams(Object.entries(filters).filter(([, value]) => value !== ''))
  return request('/api/items/search?' + params)
}
