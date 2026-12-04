<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { Message } from '@arco-design/web-vue'
import { api, post } from '../api'

const props = defineProps({ members: { type: Array, default: () => [] } })

const reviews = ref([])
const busy = ref(false)
const error = ref('')
const state = ref('SUBMITTED')
const rejectModal = ref(false)
const rejectTarget = ref(null)
const rejectNote = ref('')
const detail = ref(null)
const detailOpen = ref(false)

const pending = computed(() => reviews.value.filter(r => r.status === 'SUBMITTED').length)
const kindLabel = kind => ({ SKILL: '技能', EXPERT: '专家', CONNECTOR: '连接器' })[kind] || kind
const statusLabel = status => ({ DRAFT: '草稿', SUBMITTED: '待审核', PUBLISHED: '已发布', REJECTED: '已驳回', RETIRED: '已下架' })[status] || status
const statusColor = status => ({ DRAFT: 'gray', SUBMITTED: 'orange', PUBLISHED: 'green', REJECTED: 'red', RETIRED: 'gray' })[status] || 'gray'
const submitter = row => props.members.find(m => m.id === row.submittedBy)?.displayName || '已移除成员'

async function run(fn) {
  error.value = ''
  try { return await fn() } catch (e) { error.value = e.message; Message.error(e.message); throw e }
}

async function load() {
  busy.value = true
  try {
    await run(async () => { reviews.value = await api(`/admin/resources/reviews?state=${state.value}`) })
  } finally { busy.value = false }
}

async function approve(row) {
  try {
    await run(async () => {
      await post(`/admin/resources/reviews/${encodeURIComponent(row.id)}/approve`, { note: '' })
      await load()
      Message.success('已批准并发布，旧版本自动下架')
    })
  } catch {}
}

function openReject(row) { rejectTarget.value = row; rejectNote.value = ''; rejectModal.value = true }

async function confirmReject() {
  if (!rejectNote.value.trim()) return Message.warning('请填写驳回原因，作者会看到它')
  try {
    await run(async () => {
      await post(`/admin/resources/reviews/${encodeURIComponent(rejectTarget.value.id)}/reject`, { note: rejectNote.value.trim() })
      rejectModal.value = false
      await load()
      Message.success('已驳回')
    })
  } catch {}
}

async function openDetail(row) {
  detail.value = { ...row, payload: '' }
  detailOpen.value = true
  try {
    const full = await api(`/admin/resources/assets/${encodeURIComponent(row.id)}`)
    detail.value = { ...row, payload: full.payload }
  } catch {}
}

onMounted(load)
</script>

<template>
  <section class="content-panel">
    <div class="panel-head">
      <div>
        <h2>市场审核</h2>
        <p class="muted">成员可以提交技能、专家与连接器；只有管理员批准后才会发布并可分配。驳回时请写清原因，作者可修改后重新提交。</p>
      </div>
      <div class="panel-actions">
        <a-radio-group v-model="state" type="button" @change="load">
          <a-radio value="SUBMITTED">待审核（{{ pending }}）</a-radio>
          <a-radio value="ALL">全部提交</a-radio>
        </a-radio-group>
        <a-button @click="load"><template #icon><icon-refresh /></template>刷新</a-button>
      </div>
    </div>

    <a-alert v-if="error" type="error">{{ error }}</a-alert>

    <a-table :data="reviews" :loading="busy" row-key="id" :bordered="false" :pagination="{ pageSize: 10 }">
      <template #columns>
        <a-table-column title="类型" :width="90">
          <template #cell="{ record }"><a-tag>{{ kindLabel(record.kind) }}</a-tag></template>
        </a-table-column>
        <a-table-column title="名称" data-index="name" />
        <a-table-column title="版本" :width="90" data-index="version" />
        <a-table-column title="提交人" :width="120">
          <template #cell="{ record }">{{ submitter(record) }}</template>
        </a-table-column>
        <a-table-column title="变更说明" data-index="changelog" ellipsis />
        <a-table-column title="状态" :width="100">
          <template #cell="{ record }"><a-badge :status="statusColor(record.status)" :text="statusLabel(record.status)" /></template>
        </a-table-column>
        <a-table-column title="操作" :width="220">
          <template #cell="{ record }">
            <a-space>
              <a-button type="text" size="small" @click="openDetail(record)">查看</a-button>
              <template v-if="record.status === 'SUBMITTED'">
                <a-button type="text" size="small" status="success" @click="approve(record)">批准</a-button>
                <a-button type="text" size="small" status="danger" @click="openReject(record)">驳回</a-button>
              </template>
              <span v-else-if="record.reviewNote" class="muted">{{ record.reviewNote }}</span>
            </a-space>
          </template>
        </a-table-column>
      </template>
    </a-table>
  </section>

  <a-modal v-model:visible="rejectModal" title="驳回提交" ok-text="驳回" :mask-closable="false" @ok="confirmReject">
    <p>驳回「{{ rejectTarget?.name }} {{ rejectTarget?.version }}」</p>
    <a-textarea v-model="rejectNote" placeholder="说明需要修改的内容（必填）" :auto-size="{ minRows: 3, maxRows: 6 }" />
  </a-modal>

  <a-drawer v-model:visible="detailOpen" :width="640" title="提交内容" :footer="false">
    <template v-if="detail">
      <h3>{{ detail.name }} <small class="muted">{{ detail.version }}</small></h3>
      <p class="muted">{{ kindLabel(detail.kind) }} · {{ statusLabel(detail.status) }} · 提交人 {{ submitter(detail) }}</p>
      <p v-if="detail.description">{{ detail.description }}</p>
      <p v-if="detail.changelog"><strong>变更说明：</strong>{{ detail.changelog }}</p>
      <h4>manifest</h4>
      <pre class="code">{{ detail.manifest }}</pre>
      <h4>payload</h4>
      <pre class="code">{{ detail.payload || '（读取中）' }}</pre>
      <p v-if="detail.reviewNote"><strong>审核意见：</strong>{{ detail.reviewNote }}</p>
    </template>
  </a-drawer>
</template>

<style scoped>
.panel-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; margin-bottom: 16px; }
.panel-actions { display: flex; gap: 8px; align-items: center; }
.code { max-height: 240px; overflow: auto; padding: 12px; border-radius: 8px; background: var(--color-fill-2); font-size: 12px; }
</style>
