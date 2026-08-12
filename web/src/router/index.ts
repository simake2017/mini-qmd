import { createRouter, createWebHistory } from 'vue-router'
import type { RouteRecordRaw } from 'vue-router'

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    name: 'Home',
    component: () => import('../views/HomeView.vue'),
    meta: { title: '首页', icon: 'HomeFilled' },
  },
  {
    path: '/search',
    name: 'Search',
    component: () => import('../views/SearchView.vue'),
    meta: { title: '搜索', icon: 'Search' },
  },
  {
    path: '/collections',
    name: 'Collections',
    component: () => import('../views/CollectionsView.vue'),
    meta: { title: '集合管理', icon: 'Folder' },
  },
  {
    path: '/collections/:name',
    name: 'CollectionDetail',
    component: () => import('../views/CollectionDetailView.vue'),
    meta: { title: '集合详情', icon: 'Folder', hidden: true },
  },
  {
    path: '/documents/:docId',
    name: 'DocumentView',
    component: () => import('../views/DocumentView.vue'),
    meta: { title: '文档查看', icon: 'Document', hidden: true },
  },
  {
    path: '/tools',
    name: 'Tools',
    component: () => import('../views/ToolsView.vue'),
    meta: { title: 'LLM 工具台', icon: 'Tools' },
  },
  {
    path: '/status',
    name: 'Status',
    component: () => import('../views/StatusView.vue'),
    meta: { title: '状态监控', icon: 'Monitor' },
  },
  {
    path: '/benchmark',
    name: 'Benchmark',
    component: () => import('../views/BenchmarkView.vue'),
    meta: { title: '评测展示', icon: 'DataAnalysis' },
  },
]

const router = createRouter({
  history: createWebHistory(),
  routes,
})

router.beforeEach((to, from, next) => {
  const title = to.meta.title as string
  if (title) {
    document.title = `${title} - mini-qmd`
  }
  next()
})

export default router
