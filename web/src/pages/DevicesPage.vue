<script setup>
import { computed, onMounted, ref } from 'vue'
import { Message } from '@arco-design/web-vue'
import { api } from '../api'

const devices = ref([])
const installations = ref([])
const busy = ref(false)
const error = ref('')

const online = computed(() => devices.value.filter(d => d.status === 'ACTIVE').length)

function relativeTime(ms) {
  if (!ms) return '—'
  const delta = Date.now() - ms
  if (delta < 60_000) return '刚刚'
  if (delta < 3_600_000) return `${Math.floor(delta / 60_000)} 分钟前`
  if (delta < 86_400_000) return `${Math.floor(delta / 3_600_000)} 小时前`
  return new Date(ms).toLocaleDateString()
}

const stateLabel = state => ({ INSTALLED: '已安装', FAILED: '失败', REMOVED: '已移除' })[state] || state
const stateColor = state => ({ INSTALLED: 'green', FAILED: 'red', REMOVED: 'orange' })[state] || 'gray'

async function run(fn) {
  error.value = ''
  try { return await fn() } catch (e) { error.value = e.message; Message.error(e.message); throw e }
}

async function load() {
  busy.value = true
  try {
    await run(async () => {
      const [d, i] = await Promise.all([api('/admin/resources/devices'), api('/admin/resources/installations')])
      devices.value = d
      installations.value = i
    })
  } finally { busy.value = false }
}

onMounted(load)
</script>

<template>
  <section class="content-panel">
    <div class="panel-head">
      <div>
        <h2>设备与安装</h2>
        <p class="muted">成员客户端心跳与安装回执。用于确认「已分配」是否真的「已安装」。</p>
      </div>
      <div class="panel-actions">
        <a-tag color="arcoblue">活跃设备 {{ online }}</a-tag>
        <a-button @click="load"><template #icon><icon-refresh /></template>刷新</a-button>
      </div>
    </div>

    <a-alert v-if="error" type="error">{{ error }}</a-alert>

    <h3 class="sub-title">设备</h3>
    <a-table :data="devices" :loading="busy" row-key="id" :bordered="false" :pagination="{ pageSize: 10 }">
      <template #columns>
        <a-table-column title="成员" data-index="memberName" />
        <a-table-column title="设备 ID" data-index="deviceId" ellipsis />
        <a-table-column title="平台" :width="110">
          <template #cell="{ record }">{{ record.platform || '—' }}</template>
        </a-table-column>
        <a-table-column title="客户端版本" :width="120">
          <template #cell="{ record }">{{ record.clientVersion || '—' }}</template>
        </a-table-column>
        <a-table-column title="最后心跳" :width="140">
          <template #cell="{ record }">{{ relativeTime(record.lastSeenAt) }}</template>
        </a-table-column>
      </template>
    </a-table>

    <h3 class="sub-title">安装回执</h3>
    <a-table :data="installations" row-key="deviceId + assetId" :bordered="false" :pagination="{ pageSize: 10 }">
      <template #columns>
        <a-table-column title="成员" data-index="memberName" />
        <a-table-column title="设备 ID" data-index="deviceId" ellipsis />
        <a-table-column title="资产" data-index="assetName" />
        <a-table-column title="版本" data-index="version" :width="100" />
        <a-table-column title="状态" :width="100">
          <template #cell="{ record }"><a-badge :status="stateColor(record.state)" :text="stateLabel(record.state)" /></template>
        </a-table-column>
        <a-table-column title="上报时间" :width="170">
          <template #cell="{ record }">{{ new Date(record.reportedAt).toLocaleString() }}</template>
        </a-table-column>
      </template>
    </a-table>
  </section>
</template>

<style scoped>
.panel-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; margin-bottom: 16px; }
.panel-actions { display: flex; gap: 8px; align-items: center; }
.sub-title { margin: 20px 0 10px; font-size: 15px; }
</style>
