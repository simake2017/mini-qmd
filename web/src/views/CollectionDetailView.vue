<template>
  <div class="collection-detail-view">
    <el-card>
      <template #header>
        <span>集合详情 - {{ collectionName }}</span>
      </template>
      <el-empty description="集合详情功能开发中..." />
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'

const route = useRoute()
const collectionName = computed(() => route.params.name as string)
</script>

<style scoped>
.collection-detail-view {
  max-width: 1200px;
  margin: 0 auto;
}
</style>
