<template>
  <div class="collections-view">
    <el-card>
      <template #header>
        <div class="card-header">
          <span>集合管理</span>
          <el-button type="primary" @click="showCreateDialog">
            <el-icon><Plus /></el-icon>
            添加集合
          </el-button>
        </div>
      </template>
      <el-table :data="collections" stripe>
        <el-table-column prop="name" label="名称" />
        <el-table-column prop="path" label="路径" />
        <el-table-column prop="document_count" label="文档数" width="100" />
        <el-table-column prop="embedded_count" label="已嵌入" width="100" />
        <el-table-column label="操作" width="200">
          <template #default="{ row }">
            <el-button size="small" @click="viewCollection(row.name)">查看</el-button>
            <el-button size="small" type="danger" @click="deleteCollection(row.name)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { Plus } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { collectionApi } from '../api'
import type { Collection } from '../types'

const router = useRouter()
const collections = ref<Collection[]>([])

const fetchCollections = async () => {
  try {
    collections.value = await collectionApi.list()
  } catch (error) {
    console.error('Failed to fetch collections:', error)
  }
}

const showCreateDialog = () => {
  ElMessage.info('添加集合功能开发中...')
}

const viewCollection = (name: string) => {
  router.push(`/collections/${name}`)
}

const deleteCollection = async (name: string) => {
  try {
    await ElMessageBox.confirm(`确定要删除集合 "${name}" 吗？`, '确认删除', {
      type: 'warning',
    })
    await collectionApi.delete(name)
    ElMessage.success('删除成功')
    fetchCollections()
  } catch (error) {
    if (error !== 'cancel') {
      console.error('Failed to delete collection:', error)
    }
  }
}

onMounted(() => {
  fetchCollections()
})
</script>

<style scoped>
.collections-view {
  max-width: 1200px;
  margin: 0 auto;
}

.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
</style>
