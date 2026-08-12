<template>
  <div class="status-view">
    <el-row :gutter="20">
      <el-col :span="12">
        <el-card>
          <template #header>
            <span>系统状态</span>
          </template>
          <el-descriptions :column="1" border>
            <el-descriptions-item label="版本">{{ systemStatus.version }}</el-descriptions-item>
            <el-descriptions-item label="运行时间">{{ systemStatus.uptime_seconds }} 秒</el-descriptions-item>
            <el-descriptions-item label="集合数量">{{ systemStatus.collections_count }}</el-descriptions-item>
            <el-descriptions-item label="文档数量">{{ systemStatus.documents_count }}</el-descriptions-item>
          </el-descriptions>
        </el-card>
      </el-col>

      <el-col :span="12">
        <el-card>
          <template #header>
            <span>GPU 状态</span>
          </template>
          <el-descriptions :column="1" border>
            <el-descriptions-item label="可用">
              <el-tag :type="gpuInfo.available ? 'success' : 'info'">
                {{ gpuInfo.available ? '是' : '否' }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item v-if="gpuInfo.available" label="设备">
              {{ gpuInfo.device_name }}
            </el-descriptions-item>
            <el-descriptions-item v-if="gpuInfo.available" label="VRAM">
              {{ gpuInfo.vram_free_mb }}MB / {{ gpuInfo.vram_total_mb }}MB
            </el-descriptions-item>
            <el-descriptions-item v-if="gpuInfo.available" label="推荐层数">
              {{ gpuInfo.recommended_layers }}
            </el-descriptions-item>
          </el-descriptions>
        </el-card>
      </el-col>
    </el-row>

    <el-card style="margin-top: 20px">
      <template #header>
        <span>模型状态</span>
      </template>
      <el-descriptions :column="3" border>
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
        <el-descriptions-item label="生成模型">
          <el-tag :type="modelStatus.generate.loaded ? 'success' : 'warning'">
            {{ modelStatus.generate.loaded ? '已加载' : '未加载' }}
          </el-tag>
        </el-descriptions-item>
      </el-descriptions>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { statusApi } from '../api'
import type { SystemStatus, GpuInfo, ModelStatus } from '../types'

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
  } catch (error) {
    console.error('Failed to fetch status:', error)
  }
}

onMounted(() => {
  fetchStatus()
})
</script>

<style scoped>
.status-view {
  max-width: 1200px;
  margin: 0 auto;
}
</style>
