<template>
  <div class="tools-view">
    <el-tabs>
      <el-tab-pane label="嵌入测试">
        <el-card>
          <el-input
            v-model="embedText"
            type="textarea"
            :rows="4"
            placeholder="输入文本..."
          />
          <el-button type="primary" style="margin-top: 10px" @click="testEmbed">
            测试嵌入
          </el-button>
          <div v-if="embedResult" style="margin-top: 20px">
            <p>维度: {{ embedResult.dimensions }}</p>
            <p>前 10 个分量: {{ embedResult.embedding.slice(0, 10).map(v => v.toFixed(4)).join(', ') }}...</p>
          </div>
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="重排测试">
        <el-card>
          <el-empty description="重排测试功能开发中..." />
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="生成测试">
        <el-card>
          <el-empty description="生成测试功能开发中..." />
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="Token 计数">
        <el-card>
          <el-empty description="Token 计数功能开发中..." />
        </el-card>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { llmApi } from '../api'
import type { EmbedResponse } from '../types'

const embedText = ref('')
const embedResult = ref<EmbedResponse | null>(null)

const testEmbed = async () => {
  if (!embedText.value.trim()) return

  try {
    embedResult.value = await llmApi.embed({ text: embedText.value })
  } catch (error) {
    console.error('Embed test failed:', error)
  }
}
</script>

<style scoped>
.tools-view {
  max-width: 1000px;
  margin: 0 auto;
}
</style>
