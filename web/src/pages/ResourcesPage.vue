<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { Message, Modal } from '@arco-design/web-vue'
import { api, post } from '../api'

const props = defineProps({
  members: { type: Array, default: () => [] },
  departments: { type: Array, default: () => [] },
})

const assets = ref([])
const assignments = ref([])
const busy = ref(false)
const error = ref('')
const kindFilter = ref('')
const assetModal = ref(false)
const assignModal = ref(false)
const editing = ref(null)
const saving = ref(false)
const assignTarget = ref(null)
const versions = ref([])
const versionsOpen = ref(false)
const versionsTitle = ref('')

const form = reactive({ kind: 'SKILL', name: '', version: '1.0.0', description: '', manifest: '{\n  \"entry\": \"SKILL.md\"\n}', payload: '{\n  \"files\": {}\n}', expectedRevision: 0 })
const assignForm = reactive({ subjectType: 'ORGANIZATION', subjectId: '', policy: 'OPTIONAL' })

const kindLabel = kind => ({ SKILL: '技能', EXPERT: '专家', CONNECTOR: '连接器' })[kind] || kind
const statusLabel = status => ({ DRAFT: '草稿', SUBMITTED: '待审核', PUBLISHED: '已发布', REJECTED: '已驳回', RETIRED: '已下架' })[status] || status
const policyLabel = policy => ({ REQUIRED: '必装', OPTIONAL: '可选', BLOCKED: '禁用' })[policy] || policy
const statusColor = status => ({ DRAFT: 'gray', SUBMITTED: 'orange', PUBLISHED: 'green', REJECTED: 'red', RETIRED: 'gray' })[status] || 'gray'
const policyColor = policy => ({ REQUIRED: 'arcoblue', OPTIONAL: 'green', BLOCKED: 'red' })[policy] || 'gray'

const filtered = computed(() => kindFilter.value ? assets.value.filter(a => a.kind === kindFilter.value) : assets.value)
const assignmentCount = id => assignments.value.filter(a => a.assetId === id).length

function subjectName(row) {
  if (row.subjectType === 'ORGANIZATION') return '全组织'
  if (row.subjectType === 'DEPARTMENT') return props.departments.find(d => d.id === row.subjectId)?.name || '已删除部门'
  return props.members.find(m => m.id === row.subjectId)?.displayName || '已移除成员'
}
const scopeLabel = row => ({ ORGANIZATION: '组织', DEPARTMENT: '部门', MEMBER: '成员' })[row.subjectType] || row.subjectType

async function run(fn) {
  error.value = ''
  try { return await fn() } catch (e) { error.value = e.message; Message.error(e.message); throw e }
}

async function load() {
  busy.value = true
  try {
    await run(async () => {
      const [a, s] = await Promise.all([api('/admin/resources/assets'), api('/admin/resources/assignments')])
      assets.value = a
      assignments.value = s
    })
  } finally { busy.value = false }
}

function openAsset(asset = null) {
  editing.value = asset
  Object.assign(form, asset
    ? { kind: asset.kind, name: asset.name, version: asset.version, description: asset.description, manifest: asset.manifest, payload: '', expectedRevision: asset.revision }
    : { kind: 'SKILL', name: '', version: '1.0.0', description: '', manifest: '{\n  \"entry\": \"SKILL.md\"\n}', payload: '{\n  \"files\": {}\n}', expectedRevision: 0 })
  if (asset) {
    api(`/admin/resources/assets/${encodeURIComponent(asset.id)}`).then(detail => { form.payload = detail.payload }).catch(() => {})
  }
  assetModal.value = true
}

function validateJson(value, label) {
  try { JSON.parse(value) } catch { Message.warning(label + ' 不是合法 JSON'); return false }
  return true
}

async function saveAsset() {
  if (!form.name.trim() || !form.version.trim()) return Message.warning('请填写名称和版本')
  if (!validateJson(form.manifest, 'manifest') || !validateJson(form.payload, 'payload')) return
  saving.value = true
  try {
    await run(async () => {
      if (editing.value) {
        await api(`/admin/resources/assets/${encodeURIComponent(editing.value.id)}`, {
          method: 'PUT',
          body: JSON.stringify({ kind: form.kind, name: form.name, version: form.version, description: form.description, manifest: form.manifest, payload: form.payload, expectedRevision: form.expectedRevision }),
        })
      } else {
        await post('/admin/resources/assets', { kind: form.kind, name: form.name, version: form.version, description: form.description, manifest: form.manifest, payload: form.payload, expectedRevision: 0 })
      }
      assetModal.value = false
      await load()
      Message.success(editing.value ? '资产已保存' : '资产已创建，发布后可分配')
    })
  } finally { saving.value = false }
}

async function publish(asset) {
  try {
    await run(async () => {
      await post(`/admin/resources/assets/${encodeURIComponent(asset.id)}/publish`, {})
      await load()
      Message.success('已发布')
    })
  } catch {}
}

async function retire(asset) {
  Modal.confirm({
    title: `下架「${asset.name}」`,
    content: '下架后成员不再收到该资产，已有安装不会被自动卸载。',
    onOk: async () => { await run(async () => { await post(`/admin/resources/assets/${encodeURIComponent(asset.id)}/retire`, {}); await load(); Message.success('已下架') }) },
  })
}

function openAssign(asset) {
  assignTarget.value = asset
  Object.assign(assignForm, { subjectType: 'ORGANIZATION', subjectId: '', policy: 'OPTIONAL' })
  assignModal.value = true
}

async function saveAssign() {
  if (assignForm.subjectType !== 'ORGANIZATION' && !assignForm.subjectId) return Message.warning('请选择分配对象')
  saving.value = true
  try {
    await run(async () => {
      await api('/admin/resources/assignments', {
        method: 'PUT',
        body: JSON.stringify({ assetId: assignTarget.value.id, subjectType: assignForm.subjectType, subjectId: assignForm.subjectType === 'ORGANIZATION' ? '' : assignForm.subjectId, policy: assignForm.policy }),
      })
      assignModal.value = false
      await load()
      Message.success('分配已保存')
    })
  } finally { saving.value = false }
}

async function removeAssignment(row) {
  Modal.confirm({
    title: '删除分配',
    content: `确认删除「${row.assetName}」对${scopeLabel(row)}「${subjectName(row)}」的分配？`,
    onOk: async () => { await run(async () => { await api(`/admin/resources/assignments/${encodeURIComponent(row.id)}`, { method: 'DELETE' }); await load(); Message.success('已删除') }) },
  })
}

async function openVersions(asset) {
  versionsTitle.value = asset.name
  versions.value = []
  versionsOpen.value = true
  try { versions.value = await api(`/admin/resources/assets/${encodeURIComponent(asset.id)}/versions`) } catch {}
}

onMounted(load)
</script>

<template>
  <section class="content-panel">
    <div class="panel-head">
      <div>
        <h2>能力分发</h2>
        <p class="muted">台账由组织维护，按组织、部门或成员分配。成员端拉取到的就是这里的生效策略。</p>
      </div>
      <div class="panel-actions">
        <a-select v-model="kindFilter" style="width: 130px" placeholder="全部类型">
          <a-option value="">全部类型</a-option>
          <a-option value="SKILL">技能</a-option>
          <a-option value="EXPERT">专家</a-option>
          <a-option value="CONNECTOR">连接器</a-option>
        </a-select>
        <a-button type="primary" @click="openAsset()"><template #icon><icon-plus /></template>新建资产</a-button>
      </div>
    </div>

    <a-alert v-if="error" type="error">{{ error }}</a-alert>

    <a-table :data="filtered" :loading="busy" row-key="id" :bordered="false" :pagination="{ pageSize: 10 }">
      <template #columns>
        <a-table-column title="类型" :width="96">
          <template #cell="{ record }"><a-tag>{{ kindLabel(record.kind) }}</a-tag></template>
        </a-table-column>
        <a-table-column title="名称" data-index="name" />
        <a-table-column title="版本" data-index="version" :width="100" />
        <a-table-column title="状态" :width="100">
          <template #cell="{ record }"><a-badge :status="statusColor(record.status)" :text="statusLabel(record.status)" /></template>
        </a-table-column>
        <a-table-column title="分配" :width="80">
          <template #cell="{ record }">{{ assignmentCount(record.id) }}</template>
        </a-table-column>
        <a-table-column title="更新时间" :width="170">
          <template #cell="{ record }">{{ new Date(record.updatedAt).toLocaleString() }}</template>
        </a-table-column>
        <a-table-column title="操作" :width="230">
          <template #cell="{ record }">
            <a-space>
              <a-button type="text" size="small" :disabled="record.status === 'PUBLISHED'" @click="openAsset(record)">编辑</a-button>
              <a-button type="text" size="small" :disabled="record.status !== 'DRAFT'" @click="publish(record)">发布</a-button>
              <a-button type="text" size="small" :disabled="record.status !== 'PUBLISHED'" @click="openAssign(record)">分配</a-button>
              <a-button type="text" size="small" @click="openVersions(record)">版本</a-button>
              <a-button type="text" size="small" status="danger" :disabled="record.status === 'RETIRED'" @click="retire(record)">下架</a-button>
            </a-space>
          </template>
        </a-table-column>
      </template>
    </a-table>
  </section>

  <section class="content-panel">
    <h2>生效分配</h2>
    <p class="muted">优先级：成员 &gt; 最近部门 &gt; 组织；同一层级 禁用 &gt; 必装 &gt; 可选。</p>
    <a-table :data="assignments" row-key="id" :bordered="false" :pagination="{ pageSize: 10 }">
      <template #columns>
        <a-table-column title="资产" data-index="assetName" />
        <a-table-column title="类型" :width="96">
          <template #cell="{ record }">{{ kindLabel(record.kind) }}</template>
        </a-table-column>
        <a-table-column title="范围" :width="90">
          <template #cell="{ record }">{{ scopeLabel(record) }}</template>
        </a-table-column>
        <a-table-column title="对象" :width="160">
          <template #cell="{ record }">{{ subjectName(record) }}</template>
        </a-table-column>
        <a-table-column title="策略" :width="100">
          <template #cell="{ record }"><a-tag :color="policyColor(record.policy)">{{ policyLabel(record.policy) }}</a-tag></template>
        </a-table-column>
        <a-table-column title="操作" :width="90">
          <template #cell="{ record }"><a-button type="text" size="small" status="danger" @click="removeAssignment(record)">删除</a-button></template>
        </a-table-column>
      </template>
    </a-table>
  </section>

  <a-modal v-model:visible="assetModal" :title="editing ? '编辑资产' : '新建资产'" :width="720" :mask-closable="false" @ok="saveAsset" :confirm-loading="saving" ok-text="保存">
    <a-form :model="form" layout="vertical">
      <a-grid :cols="2" :col-gap="16">
        <a-grid-item>
          <a-form-item label="类型">
            <a-select v-model="form.kind" :disabled="!!editing && editing.status === 'PUBLISHED'">
              <a-option value="SKILL">技能</a-option>
              <a-option value="EXPERT">专家</a-option>
              <a-option value="CONNECTOR">连接器</a-option>
            </a-select>
          </a-form-item>
        </a-grid-item>
        <a-grid-item>
          <a-form-item label="版本"><a-input v-model="form.version" placeholder="1.0.0" /></a-form-item>
        </a-grid-item>
      </a-grid>
      <a-form-item label="名称"><a-input v-model="form.name" placeholder="例如：周报助手" /></a-form-item>
      <a-form-item label="说明"><a-input v-model="form.description" placeholder="一句话说明用途" /></a-form-item>
      <a-form-item label="manifest（JSON）">
        <a-textarea v-model="form.manifest" :auto-size="{ minRows: 4, maxRows: 10 }" />
      </a-form-item>
      <a-form-item label="payload（JSON，实际分发内容）">
        <a-textarea v-model="form.payload" :auto-size="{ minRows: 5, maxRows: 12 }" />
      </a-form-item>
    </a-form>
  </a-modal>

  <a-drawer v-model:visible="versionsOpen" :width="760" :title="`版本历史 · ${versionsTitle}`" :footer="false">
    <a-table :data="versions" row-key="id" :pagination="false" :bordered="false">
      <template #columns>
        <a-table-column title="版本" data-index="version" :width="100" />
        <a-table-column title="状态" :width="100">
          <template #cell="{ record }"><a-badge :status="statusColor(record.status)" :text="statusLabel(record.status)" /></template>
        </a-table-column>
        <a-table-column title="变更说明" data-index="changelog" ellipsis />
        <a-table-column title="创建时间" :width="170">
          <template #cell="{ record }">{{ new Date(record.createdAt).toLocaleString() }}</template>
        </a-table-column>
        <a-table-column title="取代" :width="120">
          <template #cell="{ record }"><span class="mono muted">{{ record.supersedes ? record.supersedes.slice(0, 8) : '—' }}</span></template>
        </a-table-column>
      </template>
    </a-table>
  </a-drawer>

  <a-modal v-model:visible="assignModal" title="分配资产" :mask-closable="false" @ok="saveAssign" :confirm-loading="saving" ok-text="保存">
    <a-form :model="assignForm" layout="vertical">
      <a-form-item label="资产"><a-input :model-value="assignTarget?.name" disabled /></a-form-item>
      <a-form-item label="分配范围">
        <a-radio-group v-model="assignForm.subjectType" type="button" @change="assignForm.subjectId = ''">
          <a-radio value="ORGANIZATION">全组织</a-radio>
          <a-radio value="DEPARTMENT">部门</a-radio>
          <a-radio value="MEMBER">成员</a-radio>
        </a-radio-group>
      </a-form-item>
      <a-form-item v-if="assignForm.subjectType === 'DEPARTMENT'" label="部门">
        <a-select v-model="assignForm.subjectId" placeholder="选择部门">
          <a-option v-for="d in departments" :key="d.id" :value="d.id">{{ d.name }}</a-option>
        </a-select>
      </a-form-item>
      <a-form-item v-if="assignForm.subjectType === 'MEMBER'" label="成员">
        <a-select v-model="assignForm.subjectId" placeholder="选择成员" show-search>
          <a-option v-for="m in members" :key="m.id" :value="m.id">{{ m.displayName }}（{{ m.email }}）</a-option>
        </a-select>
      </a-form-item>
      <a-form-item label="策略">
        <a-radio-group v-model="assignForm.policy">
          <a-radio value="REQUIRED">必装</a-radio>
          <a-radio value="OPTIONAL">可选</a-radio>
          <a-radio value="BLOCKED">禁用</a-radio>
        </a-radio-group>
      </a-form-item>
    </a-form>
  </a-modal>
</template>

<style scoped>
.panel-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; margin-bottom: 16px; }
.panel-actions { display: flex; gap: 8px; align-items: center; }
</style>
