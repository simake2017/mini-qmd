<template>
  <div class="home-view">
    <el-card>
      <template #header>
        <div class="card-header">
          <span>欢迎使用 mini-qmd</span>
        </div>
      </template>
      <p>mini-qmd 是一个基于混合搜索（BM25 + 向量 + 重排）的文档搜索平台。</p>
      <el-divider />
      <el-row :gutter="20">
        <el-col :span="8">
          <el-statistic title="集合数量" :value="stats.collections">
            <template #prefix>
              <el-icon><Folder /></el-icon>
            </template>
          </el-statistic>
        </el-col>
        <el-col :span="8">
          <el-statistic title="文档数量" :value="stats.documents">
            <template #prefix>
              <el-icon><Document /></el-icon>
            </template>
          </el-statistic>
        </el-col>
        <el-col :span="8">
          <el-statistic title="系统运行时间" :value="stats.uptime">
            <template #prefix>
              <el-icon><Timer /></el-icon>
            </template>
            <template #suffix>秒</template>
          </el-statistic>
        </el-col>
      </el-row>
    </el-card>

    <el-row :gutter="20" style="margin-top: 20px">
      <el-col :span="12">
        <el-card>
          <template #header>
            <span>快速开始</span>
          </template>
          <el-space direction="vertical" fill>
            <el-button type="primary" @click="$router.push('/search')">
              <el-icon><Search /></el-icon>
              开始搜索
            </el-button>
            <el-button @click="$router.push('/collections')">
              <el-icon><Folder /></el-icon>
              管理集合
            </el-button>
            <el-button @click="$router.push('/tools')">
              <el-icon><Tools /></el-icon>
              LLM 工具台
            </el-button>
          </el-space>
        </el-card>
      </el-col>
      <el-col :span="12">
        <el-card>
          <template #header>
            <span>系统状态</span>
          </template>
          <el-descriptions :column="1" border>
            <el-descriptions-item label="版本">{{ systemStatus.version }}</el-descriptions-item>
            <el-descriptions-item label="GPU">
              <el-tag :type="gpuInfo.available ? 'success' : 'info'">
                {{ gpuInfo.available ? gpuInfo.device_name : '不可用' }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="嵌入模型">
              <el-tag :type="modelStatus.embed.loaded ? 'success' : 'warning'">
                {{ modelStatus.embed.loaded ? '已加载' : '未加载' }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="重排模型">
              <el-tag :type="modelStatus.rerank.loaded ? 'success' : 'warning'">
                {{ modelStatus.rerank.loaded ? '已加载' : '未加载' }}
              </el-tag>
            </el-descriptions-item>
          </el-descriptions>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { Folder, Document, Timer, Search, Tools } from '@element-plus/icons-vue'
import { statusApi } from '../api'
import type { SystemStatus, GpuInfo, ModelStatus } from '../types'

const stats = ref({
  collections: 0,
  documents: 0,
  uptime: 0,
})

const systemStatus = ref<SystemStatus>({
  version: '0.1.0',
  uptime_seconds: 0,
  collections_count: 0,
  documents_count: 0,
})

const gpuInfo = ref<GpuInfo>({
  available: false,
})

const modelStatus = ref<ModelStatus>({
  embed: { loaded: false },
  rerank: { loaded: false },
  generate: { loaded: false },
})

const fetchStatus = async () => {
  try {
    systemStatus.value = await statusApi.getSystemStatus()
    gpuInfo.value = await statusApi.getGpuInfo()
    modelStatus.value = await statusApi.getModelStatus()

    stats.value = {
      collections: systemStatus.value.collections_count,
      documents: systemStatus.value.documents_count,
      uptime: systemStatus.value.uptime_seconds,
    }
  } catch (error) {
    console.error('Failed to fetch status:', error)
  }
}

onMounted(() => {
  fetchStatus()
})
</script>

<style scoped>
.home-view {
  max-width: 1200px;
  margin: 0 auto;
}

.card-header {
  font-size: 18px;
  font-weight: bold;
}
</style>
