import axios from 'axios'
import type {
  SearchResponse,
  Collection,
  CollectionCreateRequest,
  Document,
  DocumentCreateRequest,
  EmbedRequest,
  EmbedResponse,
  RerankRequest,
  RerankResponse,
  GenerateRequest,
  GenerateResponse,
  SystemStatus,
  GpuInfo,
  ModelStatus,
} from '../types'

const API_BASE = import.meta.env.VITE_API_BASE || 'http://localhost:8182/api'

const api = axios.create({
  baseURL: API_BASE,
  timeout: 30000,
  headers: {
    'Content-Type': 'application/json',
  },
})

// 搜索 API
export const searchApi = {
  search: async (query: string, limit = 10, mode: 'hybrid' | 'bm25' = 'hybrid'): Promise<SearchResponse> => {
    const { data } = await api.get('/search', {
      params: { q: query, limit, mode },
    })
    return data
  },
}

// 集合 API
export const collectionApi = {
  list: async (): Promise<Collection[]> => {
    const { data } = await api.get('/collections')
    return data
  },

  get: async (name: string): Promise<Collection> => {
    const { data } = await api.get(`/collections/${name}`)
    return data
  },

  create: async (request: CollectionCreateRequest): Promise<Collection> => {
    const { data } = await api.post('/collections', request)
    return data
  },

  delete: async (name: string): Promise<void> => {
    await api.delete(`/collections/${name}`)
  },

  reindex: async (name: string): Promise<{ indexed: number; updated: number; removed: number }> => {
    const { data } = await api.post(`/collections/${name}/reindex`)
    return data
  },

  embed: async (name: string): Promise<{ embedded: number }> => {
    const { data } = await api.post(`/collections/${name}/embed`)
    return data
  },

  getContext: async (name: string): Promise<{ context: string }> => {
    const { data } = await api.get(`/collections/${name}/context`)
    return data
  },

  setContext: async (name: string, context: string): Promise<void> => {
    await api.put(`/collections/${name}/context`, { context })
  },
}

// 文档 API
export const documentApi = {
  list: async (collection: string, page = 0, size = 20): Promise<{ documents: Document[]; total: number }> => {
    const { data } = await api.get('/documents', {
      params: { collection, page, size },
    })
    return data
  },

  get: async (docId: string): Promise<Document> => {
    const { data } = await api.get(`/documents/${docId}`)
    return data
  },

  create: async (collection: string, request: DocumentCreateRequest): Promise<Document> => {
    const { data } = await api.post('/documents', { ...request, collection })
    return data
  },

  update: async (docId: string, content: string): Promise<Document> => {
    const { data } = await api.put(`/documents/${docId}`, { content })
    return data
  },

  delete: async (docId: string, hardDelete = false): Promise<void> => {
    await api.delete(`/documents/${docId}`, {
      params: { hardDelete },
    })
  },

  upload: async (collection: string, files: File[]): Promise<Document[]> => {
    const formData = new FormData()
    formData.append('collection', collection)
    files.forEach((file) => {
      formData.append('files', file)
    })

    const { data } = await api.post('/documents/upload', formData, {
      headers: {
        'Content-Type': 'multipart/form-data',
      },
    })
    return data
  },

  import: async (collection: string, url: string): Promise<Document> => {
    const { data } = await api.post('/documents/import', { collection, url })
    return data
  },

  export: async (docIds: string[], format: 'md' | 'pdf' | 'json'): Promise<Blob> => {
    const { data } = await api.get('/documents/export', {
      params: { ids: docIds.join(','), format },
      responseType: 'blob',
    })
    return data
  },

  move: async (docId: string, targetCollection: string, targetPath: string): Promise<Document> => {
    const { data } = await api.put(`/documents/${docId}/move`, {
      target_collection: targetCollection,
      target_path: targetPath,
    })
    return data
  },
}

// LLM API
export const llmApi = {
  embed: async (request: EmbedRequest): Promise<EmbedResponse> => {
    const { data } = await api.post('/embed', request)
    return data
  },

  rerank: async (request: RerankRequest): Promise<RerankResponse> => {
    const { data } = await api.post('/rerank', request)
    return data
  },

  generate: async (request: GenerateRequest): Promise<GenerateResponse> => {
    const { data } = await api.post('/generate', request)
    return data
  },

  tokenCount: async (text: string): Promise<{ count: number }> => {
    const { data } = await api.post('/token-count', { text })
    return data
  },
}

// 状态 API
export const statusApi = {
  getSystemStatus: async (): Promise<SystemStatus> => {
    const { data } = await api.get('/status')
    return data
  },

  getGpuInfo: async (): Promise<GpuInfo> => {
    const { data } = await api.get('/gpu-info')
    return data
  },

  getModelStatus: async (): Promise<ModelStatus> => {
    const { data } = await api.get('/model-status')
    return data
  },
}

export default api
