<template>
  <div class="document-view">
    <el-card>
      <template #header>
        <span>文档查看</span>
      </template>
      <el-empty description="文档查看功能开发中..." />
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'

const route = useRoute()
const docId = computed(() => route.params.docId as string)
</script>

<style scoped>
.document-view {
  max-width: 1200px;
  margin: 0 auto;
}
</style>
