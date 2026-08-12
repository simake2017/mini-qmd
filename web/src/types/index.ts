// 搜索相关类型
export interface SearchResult {
  doc_id: string
  file_path: string
  score: number
  snippet: string
  metadata?: Record<string, any>
}

export interface SearchResponse {
  query: string
  results: SearchResult[]
  total: number
  took_ms: number
}

// 集合相关类型
export interface Collection {
  name: string
  path: string
  pattern: string
  document_count: number
  embedded_count: number
  created_at: string
  updated_at: string
}

export interface CollectionCreateRequest {
  name: string
  path: string
  pattern?: string
}

// 文档相关类型
export interface Document {
  doc_id: string
  file_path: string
  collection: string
  content?: string
  metadata?: Record<string, any>
  embedded: boolean
  created_at: string
  updated_at: string
}

export interface DocumentCreateRequest {
  file_path: string
  content: string
  metadata?: Record<string, any>
}

// LLM 相关类型
export interface EmbedRequest {
  text: string
  is_query?: boolean
}

export interface EmbedResponse {
  embedding: number[]
  dimensions: number
}

export interface RerankRequest {
  query: string
  documents: string[]
}

export interface RerankResponse {
  scores: number[]
  ranked_indices: number[]
}

export interface GenerateRequest {
  prompt: string
  max_tokens?: number
  temperature?: number
}

export interface GenerateResponse {
  text: string
  tokens_used: number
}

// 状态相关类型
export interface SystemStatus {
  version: string
  uptime_seconds: number
  collections_count: number
  documents_count: number
}

export interface GpuInfo {
  available: boolean
  device_name?: string
  vram_total_mb?: number
  vram_free_mb?: number
  recommended_layers?: number
}

export interface ModelStatus {
  embed: {
    loaded: boolean
    model_name?: string
    dimensions?: number
  }
  rerank: {
    loaded: boolean
    model_name?: string
  }
  generate: {
    loaded: boolean
    model_name?: string
  }
}

// WebSocket 消息类型
export interface WsSearchRequest {
  type: 'search'
  query: string
  limit?: number
}

export interface WsSearchResult {
  type: 'result'
  result: SearchResult
  rank: number
}

export interface WsSearchComplete {
  type: 'complete'
  total: number
  took_ms: number
}

export type WsMessage = WsSearchResult | WsSearchComplete
