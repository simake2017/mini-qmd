<template>
  <div class="search-view">
    <el-card>
      <template #header>
        <span>搜索</span>
      </template>
      <el-input
        v-model="query"
        placeholder="输入搜索关键词..."
        size="large"
        @keyup.enter="handleSearch"
      >
        <template #prefix>
          <el-icon><Search /></el-icon>
        </template>
        <template #append>
          <el-button type="primary" @click="handleSearch">搜索</el-button>
        </template>
      </el-input>
    </el-card>

    <el-card v-if="results.length > 0" style="margin-top: 20px">
      <template #header>
        <span>搜索结果 ({{ results.length }} 条，耗时 {{ tookMs }}ms)</span>
      </template>
      <div v-for="(result, index) in results" :key="result.doc_id" class="search-result">
        <div class="result-header">
          <el-tag size="small">#{{ index + 1 }}</el-tag>
          <span class="result-path">{{ result.file_path }}</span>
          <el-tag type="success" size="small">{{ result.score.toFixed(3) }}</el-tag>
        </div>
        <div class="result-snippet" v-html="result.snippet"></div>
      </div>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { Search } from '@element-plus/icons-vue'
import { searchApi } from '../api'
import type { SearchResult } from '../types'

const query = ref('')
const results = ref<SearchResult[]>([])
const tookMs = ref(0)

const handleSearch = async () => {
  if (!query.value.trim()) return

  try {
    const response = await searchApi.search(query.value)
    results.value = response.results
    tookMs.value = response.took_ms
  } catch (error) {
    console.error('Search failed:', error)
  }
}
</script>

<style scoped>
.search-view {
  max-width: 1000px;
  margin: 0 auto;
}

.search-result {
  padding: 15px;
  border-bottom: 1px solid #eee;
}

.search-result:last-child {
  border-bottom: none;
}

.result-header {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}

.result-path {
  font-weight: bold;
  color: #409eff;
}

.result-snippet {
  color: #666;
  line-height: 1.6;
}

:deep(mark) {
  background-color: #ffeb3b;
  padding: 2px 4px;
  border-radius: 2px;
}
</style>
