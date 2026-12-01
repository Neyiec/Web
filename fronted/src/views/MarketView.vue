<script setup>
import { ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getCatalog } from '../api/catalog'
import { categories, conditions, price } from '../market'

const route = useRoute()
const router = useRouter()
const defaultFilters = { keyword: '', category: '', saleType: '', minPrice: '', maxPrice: '', sort: 'recent' }
const items = ref([])
const form = ref({ ...defaultFilters })
const page = ref(1)
const hasNext = ref(false)
const loading = ref(true)
const failed = ref('')
let requestId = 0

function readFilters(query) {
  return Object.fromEntries(Object.entries(defaultFilters).map(([key, fallback]) => [
    key, typeof query[key] === 'string' ? query[key] : fallback,
  ]))
}

async function load() {
  const active = ++requestId
  loading.value = true
  failed.value = ''
  try {
    const filters = readFilters(route.query)
    const result = await getCatalog({ ...filters, page: route.query.page ?? 1 })
    if (active === requestId) {
      items.value = result.items
      page.value = result.page
      hasNext.value = result.hasNext
    }
  } catch (failure) {
    if (active === requestId) failed.value = failure.message
  } finally {
    if (active === requestId) loading.value = false
  }
}

function search() {
  const query = Object.fromEntries(Object.entries(form.value).filter(([key, value]) => value !== defaultFilters[key]))
  if (router.resolve({ query }).fullPath === route.fullPath) return load()
  return router.push({ query })
}

function clearFilters() {
  form.value = { ...defaultFilters }
  return search()
}

function changePage(next) {
  router.push({ query: { ...route.query, page: next === 1 ? undefined : String(next) } })
}

watch(() => route.query, (query) => {
  form.value = readFilters(query)
  load()
}, { immediate: true })
</script>

<template>
  <main class="shell market">
    <section class="intro">
      <h1>校园闲置集市</h1>
      <p>浏览同学发布的一口价商品和限时拍卖。</p>
      <form class="market-filters" @submit.prevent="search">
        <label>搜索商品 <input v-model.trim="form.keyword" maxlength="100" placeholder="商品标题或校区" /></label>
        <label>商品分类
          <select v-model="form.category">
            <option value="">全部分类</option>
            <option v-for="(label, code) in categories" :key="code" :value="code">{{ label }}</option>
          </select>
        </label>
        <label>出售方式
          <select v-model="form.saleType">
            <option value="">全部方式</option>
            <option value="FIXED_PRICE">一口价</option>
            <option value="AUCTION">限时拍卖</option>
          </select>
        </label>
        <label>最低价（元） <input v-model="form.minPrice" type="number" min="0" max="99999999.99" step="0.01" /></label>
        <label>最高价（元） <input v-model="form.maxPrice" type="number" min="0" max="99999999.99" step="0.01" /></label>
        <label>排序
          <select v-model="form.sort">
            <option value="recent">最新发布</option>
            <option value="price-asc">价格从低到高</option>
            <option value="price-desc">价格从高到低</option>
          </select>
        </label>
        <p class="catalog-price-note">拍卖按当前价筛选和排序，无人出价时按起拍价。</p>
        <div class="actions">
          <button class="primary" :disabled="loading">查找</button>
          <button type="button" :disabled="loading" @click="clearFilters">清空筛选</button>
        </div>
      </form>
    </section>

    <section aria-labelledby="catalog-heading">
      <div class="catalog-heading">
        <h2 id="catalog-heading">商品列表</h2>
        <button type="button" :disabled="loading" @click="load">刷新商品</button>
      </div>

      <p v-if="loading" class="notice" role="status">正在加载商品…</p>
      <p v-else-if="failed" class="notice" role="alert">{{ failed }}</p>
      <p v-else-if="!items.length" class="notice" role="status">暂无符合条件的商品。</p>

      <ul v-else class="catalog">
        <li v-for="item in items" :key="item.id" class="item">
          <RouterLink :to="{ path: '/items/' + item.id, query: route.query }" class="catalog-link">
            <img v-if="item.hasImage" class="card-image" :src="'/api/items/' + item.id + '/image'" :alt="item.title" loading="lazy" />
            <p class="category">{{ categories[item.category] ?? item.category }}</p>
            <h3>{{ item.title }}</h3>
            <p class="metadata">{{ item.campus }} · {{ conditions[item.conditionCode] }}</p>
            <div class="price">
              <strong>{{ price(item.displayPrice) }}</strong>
              <span v-if="item.saleType === 'AUCTION'">{{ item.hasBids ? '当前价' : '起拍价' }}</span>
              <span v-else>一口价</span>
            </div>
          </RouterLink>
        </li>
      </ul>
      <nav v-if="!loading && !failed && (page > 1 || hasNext)" class="actions catalog-pagination" aria-label="商品分页">
        <button type="button" :disabled="page === 1" @click="changePage(page - 1)">上一页</button>
        <span>第 {{ page }} 页</span>
        <button type="button" :disabled="!hasNext" @click="changePage(page + 1)">下一页</button>
      </nav>
    </section>
  </main>
</template>
