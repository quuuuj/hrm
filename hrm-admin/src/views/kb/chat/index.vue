<template>
  <div class="chat-container">
    <!-- 左侧：历史会话列表（ChatGPT 风格边栏） -->
    <div class="chat-sidebar">
      <div class="sidebar-header">
        <el-button
          type="primary"
          icon="el-icon-plus"
          size="small"
          class="new-chat-btn"
          @click="startNewConversation"
        >
          新建对话
        </el-button>
      </div>

      <div class="conversation-list">
        <div v-if="conversations.length === 0" class="conversation-empty">
          暂无历史会话
        </div>
        <div
          v-for="item in conversations"
          :key="item.id"
          :class="['conversation-item', { active: conversationId === item.id }]"
          @click="handleConversationSelect(item.id)"
        >
          <i class="el-icon-chat-dot-round item-icon" />
          <span class="item-title" :title="item.title">{{ item.title || '新对话' }}</span>
          <i
            class="el-icon-delete item-delete"
            title="删除会话"
            @click.stop="removeConversation(item.id)"
          />
        </div>
      </div>
    </div>

    <!-- 右侧：对话区与底部输入框 -->
    <div class="chat-main">
      <!-- 顶部当前会话提示（可选/轻量） -->
      <div class="chat-header">
        <span class="header-title">{{ currentTitle }}</span>
      </div>

      <!-- 中间：对话框消息列表 -->
      <div ref="msgList" class="chat-messages" @scroll="onScroll">
        <el-skeleton v-if="loading" :rows="3" animated style="padding: 16px" />
        <div v-if="loadingMore" class="loading-more">加载中...</div>

        <div v-if="messages.length === 0 && !loading" class="chat-empty">
          <i class="el-icon-chat-dot-square empty-icon" />
          <h3>向智能问答提问</h3>
          <p>支持人事政策、薪资考勤制度与员工档案等业务咨询</p>
        </div>

        <div
          v-for="(msg, idx) in messages"
          :key="idx"
          :class="['chat-msg', msg.role === 'USER' ? 'user' : 'assistant']"
        >
          <div class="avatar-box">
            <i :class="msg.role === 'USER' ? 'el-icon-user-solid' : 'el-icon-service'" />
          </div>
          <div class="chat-bubble">
            <div class="chat-text" v-html="renderMessage(msg.content)" />
            <!-- 引用来源：仅助手回答且确有检索依据时展示，可折叠，每个分片为一个文字链接 -->
            <div v-if="msg.role !== 'USER' && groupedCitations(msg).length" class="citation-block">
              <div class="citation-title" @click="toggleCitations(msg)">
                <i :class="isCitationsOpen(msg) ? 'el-icon-arrow-down' : 'el-icon-arrow-right'" />
                参考来源（{{ groupedCitations(msg).length }}）
              </div>
              <ul v-show="isCitationsOpen(msg)" class="citation-list">
                <li
                  v-for="(group, gi) in groupedCitations(msg)"
                  :key="gi"
                  class="citation-group"
                >
                  <div class="citation-doc">
                    <i class="el-icon-document" />
                    {{ group.documentName || '未命名文档' }}
                    <span v-if="group.items.length > 1" class="citation-count">
                      {{ group.items.length }} 段
                    </span>
                  </div>
                  <div class="citation-links">
                    <span
                      v-for="(c, ci) in group.items"
                      :key="ci"
                      class="citation-link"
                      :title="citationTitle(c)"
                      @click="openCitationChunk(c)"
                    >{{ citationLabel(c) }}</span>
                  </div>
                </li>
              </ul>
            </div>
          </div>
        </div>

        <!-- 流式输出打字机 -->
        <div v-if="streaming" class="chat-msg assistant">
          <div class="avatar-box">
            <i class="el-icon-service" />
          </div>
          <div class="chat-bubble">
            <div class="chat-text">
              {{ streamingText || '思考中...' }}
              <span class="chat-cursor">|</span>
            </div>
          </div>
        </div>
      </div>

      <!-- 下方：输入框与操作栏 -->
      <div class="chat-input-wrapper">
        <div class="chat-input-card">
          <el-input
            v-model.trim="question"
            type="textarea"
            :rows="3"
            maxlength="1000"
            show-word-limit
            :disabled="streaming || loading || loadingMore"
            placeholder="输入你想咨询的人事制度或政策问题... (Enter 发送，Shift + Enter 换行)"
            @keydown.native.enter.exact.prevent="sendQuestion"
          />
          <div class="chat-input-actions">
            <span class="shortcut-tip">按 Enter 发送</span>
            <el-button
              type="primary"
              size="small"
              icon="el-icon-position"
              :loading="streaming"
              :disabled="!question"
              @click="sendQuestion"
            >
              发送
            </el-button>
          </div>
        </div>
      </div>
    </div>

    <!-- 引用切片原文弹窗 -->
    <el-dialog
      title="切片原文"
      :visible.sync="chunkDialog.visible"
      width="680px"
      append-to-body
    >
      <div v-loading="chunkDialog.loading" class="chunk-dialog-body">
        <template v-if="chunkDialog.data">
          <p class="chunk-meta">
            <i class="el-icon-document" />
            {{ chunkDialog.data.documentName || '未命名文档' }}
            <span class="chunk-index">第 {{ (chunkDialog.data.chunkIndex || 0) + 1 }} 段</span>
          </p>
          <div class="chunk-text">{{ chunkDialog.data.chunkText }}</div>
        </template>
        <p v-else-if="!chunkDialog.loading" class="chunk-empty">
          {{ chunkDialog.message }}
        </p>
      </div>
    </el-dialog>
  </div>
</template>

<script>
import { chatStream, deleteConversation, listConversations, queryCitationChunk, queryMessages } from '@/api/chat'
import { marked } from 'marked'
import DOMPurify from 'dompurify'

marked.setOptions({
  breaks: true,
  gfm: true
})

export default {
  name: 'KbChat',
  data () {
    return {
      loading: false, // 历史消息加载状态
      loadingMore: false, // 更早历史消息的分页加载状态
      conversationId: null, // 当前选中的会话 ID，null 表示新建会话
      conversations: [], // 历史会话列表
      messages: [], // 当前展示的消息列表
      hasMore: false, // 是否还有更早的历史消息可加载（游标分页）
      nextCursor: null, // 游标分页标记
      question: '', // 输入框内容
      streaming: false, // 当前回复的流式输出状态
      streamingText: '', // 流式输出中已接收的文本
      openCitations: {}, // 引用列表展开状态，按消息 ID 记录
      chunkDialog: { // 引用切片原文弹窗
        visible: false,
        loading: false,
        data: null,
        message: ''
      }
    }
  },
  computed: {
    currentTitle () {
      if (!this.conversationId) return '新建对话'
      const found = this.conversations.find(c => c.id === this.conversationId)
      return found ? found.title : '智能问答'
    }
  },
  created () {
    this.loadConversations()
  },
  methods: {
    /** 加载历史会话列表 */
    loadConversations () {
      listConversations().then(response => {
        if (response.code === 200) {
          this.conversations = response.data || []
        }
      })
    },

    /** 切换选中历史会话 */
    handleConversationSelect (id) {
      if (this.conversationId === id || this.streaming) return
      this.conversationId = id
      this.openCitations = {}
      this.refreshMessages(id)
    },

    /**
     * 拉取指定会话的最新一页消息并替换当前列表。
     * 与 handleConversationSelect 分开：流式结束后服务端已落库，需要无视
     * 「同会话 + streaming 中」的守卫强制同步，否则本轮回答不会出现在界面上。
     */
    refreshMessages (id) {
      if (!id) return Promise.resolve()
      this.loading = true
      return queryMessages(id, { size: 10 }).then(response => {
        if (response.code === 200) {
          const data = response.data || {}
          this.messages = (data.records || []).map(msg => ({
            ...msg,
            citations: this.parseCitations(msg.structuredPayload)
          }))
          this.hasMore = data.hasMore || false
          this.nextCursor = data.nextCursor || null
          this.scrollToBottom()
        } else {
          this.$message.error(response.message)
        }
      }).finally(() => {
        this.loading = false
      })
    },

    /**
     * 从消息的结构化载荷里取出引用列表。
     * 引用在落库时随助手回答一起写入 structured_payload，历史消息因此自带来源；
     * 用户消息、旧数据、解析失败一律返回空数组，界面不渲染来源区块。
     */
    parseCitations (payload) {
      if (!payload) return []
      try {
        const parsed = typeof payload === 'string' ? JSON.parse(payload) : payload
        return (parsed && parsed.citations) || []
      } catch (e) {
        return []
      }
    },

    /** 按文档名归并引用：同一份文档的多段切片合并成一条，避免列表被同源切片刷屏 */
    groupedCitations (msg) {
      const citations = (msg && msg.citations) || []
      const groups = []
      const index = {}
      citations.forEach(c => {
        const name = c.documentName || ''
        if (index[name] === undefined) {
          index[name] = groups.length
          groups.push({ documentName: name, items: [c] })
        } else {
          groups[index[name]].items.push(c)
        }
      })
      return groups
    },

    isCitationsOpen (msg) {
      return !!this.openCitations[msg.id || msg.content]
    },

    toggleCitations (msg) {
      const key = msg.id || msg.content
      this.$set(this.openCitations, key, !this.openCitations[key])
    },

    /**
     * 链接文字：取分片开头的若干字作为锚点，过长省略。
     * 分片常从句中或 Markdown 标记处切开，开头的 # > - 等符号没有信息量，先剥掉再截取；
     * 摘要为空（旧数据或清洗后无正文）时退回文档名，避免出现空链接。
     */
    citationLabel (citation) {
      const text = ((citation && citation.snippet) || '')
        .replace(/\s+/g, ' ')
        .replace(/^(?:[-—–·*>#\s])+/, '')
        .trim()
      if (!text) return (citation && citation.documentName) || '（无摘要）'
      const maxLength = 14
      return text.length <= maxLength ? text : text.substring(0, maxLength) + '…'
    },

    /** 悬停提示：链接文字只截取分片开头，补上书名为点击提供判断依据 */
    citationTitle (citation) {
      const name = (citation && citation.documentName) || '未命名文档'
      return '查看《' + name + '》原文'
    },

    /**
     * 展开某条引用的切片原文。
     * 弹窗先出现再加载，避免点击后短暂无反馈；切片可能因文档重建被清理，此时显示失效提示。
     */
    openCitationChunk (citation) {
      if (!citation || !citation.chunkId) return
      this.chunkDialog = {
        visible: true,
        loading: true,
        data: null,
        message: ''
      }
      queryCitationChunk(citation.chunkId).then(response => {
        if (response.code === 200) {
          this.chunkDialog.data = response.data
        } else {
          this.chunkDialog.message = response.message || '来源不存在或已失效'
        }
      }).catch(() => {
        this.chunkDialog.message = '切片原文加载失败，请稍后重试'
      }).finally(() => {
        this.chunkDialog.loading = false
      })
    },

    /** 重置为新会话状态，清空消息和输入 */
    startNewConversation () {
      if (this.streaming) return
      this.conversationId = null
      this.messages = []
      this.hasMore = false
      this.nextCursor = null
      this.question = ''
      this.openCitations = {}
    },

    /** 加载更早的历史消息（向上滚动触发），插入后恢复滚动位置 */
    loadMore () {
      if (!this.hasMore || this.loadingMore || !this.conversationId) return
      this.loadingMore = true
      const prevHeight = this.$refs.msgList.scrollHeight
      queryMessages(this.conversationId, {
        size: 10,
        before: this.nextCursor
      }).then(response => {
        if (response.code === 200) {
          const data = response.data || {}
          const earlier = (data.records || []).map(msg => ({
            ...msg,
            citations: this.parseCitations(msg.structuredPayload)
          }))
          this.messages.unshift(...earlier)
          this.hasMore = data.hasMore || false
          this.nextCursor = data.nextCursor || null
          this.$nextTick(() => {
            this.$refs.msgList.scrollTop = this.$refs.msgList.scrollHeight - prevHeight
          })
        }
      }).finally(() => {
        this.loadingMore = false
      })
    },

    /** 滚动监听：距顶部 ≤20px 且还有历史消息时，自动加载更多 */
    onScroll () {
      const pane = this.$refs.msgList
      if (!pane || this.loadingMore) return
      if (pane.scrollTop <= 20 && this.hasMore) {
        this.loadMore()
      }
    },

    /** 删除单个会话 */
    removeConversation (id) {
      this.$confirm('确认删除该会话记录吗？', '提示', {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消'
      }).then(() => {
        deleteConversation(id).then(response => {
          if (response.code === 200) {
            this.$message.success('会话已删除')
            if (this.conversationId === id) {
              this.startNewConversation()
            }
            this.loadConversations()
          } else {
            this.$message.error(response.message)
          }
        })
      }).catch(() => {})
    },

    /**
     * 发送消息，通过 SSE 流式接收回复。
     */
    sendQuestion () {
      if (!this.question || this.streaming) return
      const content = this.question
      this.messages.push({ role: 'USER', content })
      this.question = ''
      this.streaming = true
      this.streamingText = ''
      this.scrollToBottom()

      chatStream(
        { sessionId: this.conversationId, message: content },
        (token) => {
          this.streamingText += token
          this.scrollToBottom()
        },
        (meta) => {
          this.conversationId = meta.conversationId || this.conversationId
          this.streaming = false
          this.streamingText = ''
          // 服务端已落库（引用随回答写入 structured_payload），重拉后来源一并回显
          this.refreshMessages(this.conversationId)
          this.loadConversations()
        },
        (err) => {
          this.streaming = false
          if (this.streamingText) {
            // 已收到部分回答：保留在界面上，不回退成错误提示
            this.messages.push({ role: 'ASSISTANT', content: this.streamingText })
            this.streamingText = ''
            this.$message.error(err.message || '回答未完整生成，请重试')
          } else {
            this.streamingText = ''
            this.$message.error(err.message || '智能问答暂时不可用，请稍后再试')
          }
          // 提问已经落库（服务端先写 USER 消息），同步一次以显示真实历史
          this.refreshMessages(this.conversationId)
        }
      )
    },

    /** 滚动到消息底部 */
    scrollToBottom () {
      this.$nextTick(() => {
        const el = this.$refs.msgList
        if (el) el.scrollTop = el.scrollHeight
      })
    },

    /** Markdown 渲染（DOMPurify 消毒，知识库文档内容会经模型回显，不可直接进 v-html） */
    renderMessage (content) {
      if (!content) return ''
      return DOMPurify.sanitize(marked.parse(content))
    }
  }
}
</script>

<style scoped>
.chat-container {
  height: calc(100vh - 110px);
  display: flex;
  background: #fff;
  border-radius: 8px;
  overflow: hidden;
  box-shadow: 0 2px 12px 0 rgba(0, 0, 0, 0.05);
  margin-top: 10px;
}

/* 左侧边栏 */
.chat-sidebar {
  width: 260px;
  border-right: 1px solid #ebeef5;
  background-color: #f7f8fa;
  display: flex;
  flex-direction: column;
}

.sidebar-header {
  padding: 16px;
  border-bottom: 1px solid #ebeef5;
}

.new-chat-btn {
  width: 100%;
}

.conversation-list {
  flex: 1;
  overflow-y: auto;
  padding: 8px;
}

.conversation-empty {
  text-align: center;
  color: #909399;
  font-size: 13px;
  padding-top: 40px;
}

.conversation-item {
  display: flex;
  align-items: center;
  padding: 10px 12px;
  border-radius: 6px;
  margin-bottom: 4px;
  cursor: pointer;
  color: #606266;
  font-size: 14px;
  transition: all 0.2s;
}

.conversation-item:hover {
  background-color: #ebedf0;
}

.conversation-item.active {
  background-color: #e6f1fc;
  color: #409eff;
  font-weight: 500;
}

.item-icon {
  margin-right: 8px;
  font-size: 16px;
}

.item-title {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.item-delete {
  margin-left: 6px;
  font-size: 14px;
  color: #909399;
  display: none;
}

.conversation-item:hover .item-delete {
  display: inline-block;
}

.item-delete:hover {
  color: #f56c6c;
}

/* 右侧主区域 */
.chat-main {
  flex: 1;
  display: flex;
  flex-direction: column;
  background-color: #fff;
}

.chat-header {
  height: 48px;
  padding: 0 20px;
  display: flex;
  align-items: center;
  border-bottom: 1px solid #ebeef5;
  font-size: 15px;
  font-weight: 500;
  color: #303133;
}

.chat-messages {
  flex: 1;
  overflow-y: auto;
  padding: 24px 32px;
}

.loading-more {
  text-align: center;
  padding: 8px;
  color: #909399;
  font-size: 12px;
}

.chat-empty {
  text-align: center;
  padding-top: 100px;
  color: #909399;
}

.empty-icon {
  font-size: 56px;
  color: #dcdfe6;
  margin-bottom: 12px;
}

.chat-empty h3 {
  font-size: 18px;
  color: #303133;
  margin-bottom: 8px;
}

.chat-empty p {
  font-size: 14px;
  color: #909399;
}

.chat-msg {
  display: flex;
  margin-bottom: 24px;
  gap: 12px;
}

.avatar-box {
  width: 36px;
  height: 36px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 18px;
  flex-shrink: 0;
}

.chat-msg.user {
  flex-direction: row-reverse;
}

.chat-msg.user .avatar-box {
  background-color: #409eff;
  color: #fff;
}

.chat-msg.assistant .avatar-box {
  background-color: #eef5fe;
  color: #409eff;
}

.chat-bubble {
  max-width: 72%;
  padding: 12px 16px;
  border-radius: 8px;
  font-size: 14px;
  line-height: 1.6;
  word-break: break-word;
}

.chat-msg.user .chat-bubble {
  background: #409eff;
  color: #fff;
  border-top-right-radius: 2px;
}

.chat-msg.assistant .chat-bubble {
  background: #f4f6f8;
  color: #303133;
  border: 1px solid #e4e7ed;
  border-top-left-radius: 2px;
}

.chat-cursor {
  animation: blink 1s infinite;
  margin-left: 2px;
  font-weight: bold;
}

/* 引用来源：折叠面板，展开后按文档分组，每个分片为一条文字链接 */
.citation-block {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px dashed #dcdfe6;
  font-size: 12px;
}

.citation-title {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: #909399;
  cursor: pointer;
  user-select: none;
}

.citation-title:hover {
  color: #409eff;
}

.citation-list {
  list-style: none;
  margin: 8px 0 0;
  padding: 0;
}

.citation-group {
  margin-bottom: 10px;
}

.citation-group:last-child {
  margin-bottom: 0;
}

.citation-doc {
  color: #606266;
  margin-bottom: 4px;
}

.citation-count {
  color: #c0c4cc;
  margin-left: 4px;
}

/* 分片链接行：同一文档下的多条分片依次排开，超宽自动换行 */
.citation-links {
  margin-left: 18px;
  line-height: 20px;
}

.citation-link {
  color: #409eff;
  cursor: pointer;
  margin-right: 12px;
  transition: color 0.2s;
}

.citation-link:last-child {
  margin-right: 0;
}

.citation-link:hover {
  color: #66b1ff;
  text-decoration: underline;
}

/* 引用切片弹窗 */
.chunk-dialog-body {
  min-height: 120px;
}

.chunk-meta {
  margin: 0 0 12px;
  color: #606266;
  font-size: 14px;
}

.chunk-index {
  margin-left: 8px;
  color: #909399;
  font-size: 12px;
}

.chunk-text {
  max-height: 50vh;
  overflow-y: auto;
  padding: 12px 16px;
  background: #f7f8fa;
  border-radius: 6px;
  color: #303133;
  font-size: 14px;
  line-height: 1.7;
  white-space: pre-wrap;
  word-break: break-word;
}

.chunk-empty {
  text-align: center;
  color: #909399;
  padding: 32px 0;
}

@keyframes blink {
  50% {
    opacity: 0;
  }
}

/* 底部输入框 */
.chat-input-wrapper {
  padding: 16px 32px 20px;
  border-top: 1px solid #ebeef5;
  background: #fff;
}

.chat-input-card {
  border: 1px solid #dcdfe6;
  border-radius: 8px;
  padding: 8px 12px;
  background: #fff;
  transition: border-color 0.2s;
}

.chat-input-card:focus-within {
  border-color: #409eff;
}

.chat-input-card /deep/ .el-textarea__inner {
  border: none;
  padding: 0;
  resize: none;
  font-size: 14px;
}

.chat-input-actions {
  display: flex;
  justify-content: flex-end;
  align-items: center;
  margin-top: 8px;
  gap: 12px;
}

.shortcut-tip {
  font-size: 12px;
  color: #909399;
}
</style>
