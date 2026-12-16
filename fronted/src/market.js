export const categories = {
  BOOKS: '教材书籍',
  DORM: '宿舍生活',
  ELECTRONICS: '数码配件',
  SPORTS: '运动用品',
  OTHER: '其他闲置',
}

export const conditions = { NEW: '全新', LIKE_NEW: '近新', GOOD: '良好', FAIR: '有使用痕迹' }

/*
 * 校区枚举（需求-05）。必须和后端 MarketItemService.CAMPUSES 一致 ——
 * 两边不一致时表现是"下拉能选但保存 400"，所以改这里时记得同步后端。
 * 之所以不改成接口下发：校区是业务常量，不是数据，多地部署也不会不同。
 */
export const campuses = ['东校区', '西校区', '南校区', '北校区']

export const statuses = {
  DRAFT: '草稿', PENDING_REVIEW: '待审核', REJECTED: '驳回', ON_SALE: '在售',
  AUCTIONING: '竞拍中', RESERVED: '已预约', SOLD: '已售', OFF_SHELF: '已下架',
  UNSOLD: '流拍', BLOCKED: '已限制', ACTIVE: '待面交', COMPLETED: '已完成',
  CANCELLED: '已取消', CLOSED: '已关闭',
}

const money = new Intl.NumberFormat('zh-CN', {
  style: 'currency', currency: 'CNY', maximumFractionDigits: 2, minimumFractionDigits: 0,
})

export const price = (amount) => amount == null ? '—' : money.format(amount)
export const localTime = (value) => value ? new Date(value + 'Z').toLocaleString('zh-CN') : '—'
