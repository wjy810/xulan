<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { useRouter } from 'vue-router';
import {
  fetchMyProfile,
  fetchTenantSettings,
  updateMyProfile,
  updateTenantSettings,
} from '@/api/auth';
import { fetchDict } from '@/api/org';
import ErrorBanner from '@/components/common/ErrorBanner.vue';
import PageHeader from '@/components/common/PageHeader.vue';
import StatusBadge from '@/components/common/StatusBadge.vue';
import { useAsyncState } from '@/composables/useAsyncState';
import { pushToast } from '@/composables/useToast';
import { hasPermission, hydrateSession, invalidateLocalSession, useAuth } from '@/stores/auth';
import { ensureGlobalOptions } from '@/stores/options';
import type { TenantSettings } from '@/types/auth';
import type { MemberItem, OptionItem } from '@/types/domain';
import { formatErrorMessage } from '@/utils/errors';
import { formatLanguageLabel, formatRoleLabel, formatStatusBadge } from '@/utils/format';
import { COMMON_TIMEZONES, resolveTenantTimezone } from '@/utils/timezone';

const router = useRouter();
const { user } = useAuth();
const isAdmin = computed(() => hasPermission('admin'));

const profileState = useAsyncState<MemberItem>();
const settingsState = useAsyncState<TenantSettings>();
const languageDict = ref<OptionItem[]>([]);

const profileForm = reactive({
  timezone: 'Asia/Shanghai',
  oldPassword: '',
  password: '',
  confirmPassword: '',
});
const savingProfile = ref(false);

const tenantForm = reactive<TenantSettings>({
  name: '',
  timezone: 'Asia/Shanghai',
  languages: [],
  contact: '',
});
const savingTenant = ref(false);

const timezoneOptions = computed<string[]>(() => {
  const set = new Set<string>(COMMON_TIMEZONES);
  if (user.value?.timezone) set.add(user.value.timezone);
  if (user.value?.tenantTimezone) set.add(user.value.tenantTimezone);
  if (profileForm.timezone) set.add(profileForm.timezone);
  if (tenantForm.timezone) set.add(tenantForm.timezone);
  return Array.from(set);
});

const availableLanguages = computed(() => {
  if (languageDict.value.length > 0) {
    return languageDict.value.map((d) => ({
      code: d.code.toLowerCase(),
      label: `${d.name} (${d.code})`,
    }));
  }
  const codes = new Set<string>(['zh', 'en', 'ja', ...tenantForm.languages]);
  return Array.from(codes).map((code) => ({
    code,
    label: `${formatLanguageLabel(code)} (${code})`,
  }));
});

async function loadProfile(): Promise<void> {
  const res = await profileState.execute((signal) => fetchMyProfile(signal));
  if (res) {
    profileForm.timezone =
      user.value?.timezone || resolveTenantTimezone(user.value?.tenantTimezone);
  }
}

async function loadTenant(): Promise<void> {
  if (!isAdmin.value) return;
  const [res, langs] = await Promise.all([
    settingsState.execute((signal) => fetchTenantSettings(signal)),
    fetchDict('languages').catch(() => [] as OptionItem[]),
  ]);
  languageDict.value = langs;
  if (res) {
    tenantForm.name = res.name;
    tenantForm.timezone = res.timezone;
    tenantForm.languages = res.languages.map((l) => l.toLowerCase());
    tenantForm.contact = res.contact ?? '';
  }
}

async function handleSaveProfile(): Promise<void> {
  if (savingProfile.value) return;
  const changingPwd = Boolean(profileForm.password.trim());
  if (changingPwd) {
    if (!profileForm.oldPassword) {
      pushToast({ tone: 'warning', title: '修改密码时必须填写当前原密码' });
      return;
    }
    if (profileForm.password !== profileForm.confirmPassword) {
      pushToast({ tone: 'warning', title: '两次输入的新密码不一致' });
      return;
    }
    const pwd = profileForm.password;
    const byteLen = new TextEncoder().encode(pwd).length;
    if (pwd.length < 10 || byteLen > 72 || !/[a-zA-Z]/.test(pwd) || !/\d/.test(pwd)) {
      pushToast({
        tone: 'warning',
        title: '新密码不符合安全要求',
        description: '新密码至少 10 位，需包含字母与数字，且不超过 72 字节。',
      });
      return;
    }
  }

  savingProfile.value = true;
  try {
    await updateMyProfile({
      timezone: profileForm.timezone,
      oldPassword: changingPwd ? profileForm.oldPassword : undefined,
      password: changingPwd ? profileForm.password : undefined,
    });
    profileForm.oldPassword = '';
    profileForm.password = '';
    profileForm.confirmPassword = '';

    if (changingPwd) {
      invalidateLocalSession('密码已更新，所有历史会话已注销，请使用新密码重新登录。');
      pushToast({
        tone: 'success',
        title: '密码已修改，请重新登录',
      });
      await router.replace('/login');
      return;
    }

    await hydrateSession(true);
    pushToast({ tone: 'success', title: '个人显示时区已更新' });
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({ tone: 'danger', title: '保存失败', description: f.message, traceId: f.traceId });
  } finally {
    savingProfile.value = false;
  }
}

function toggleTenantLang(code: string): void {
  const normalized = code.toLowerCase();
  if (tenantForm.languages.includes(normalized)) {
    tenantForm.languages = tenantForm.languages.filter((l) => l !== normalized);
  } else {
    tenantForm.languages = [...tenantForm.languages, normalized];
  }
}

async function handleSaveTenant(): Promise<void> {
  if (savingTenant.value) return;
  if (!tenantForm.name.trim()) {
    pushToast({ tone: 'warning', title: '请输入企业名称' });
    return;
  }
  if (tenantForm.languages.length === 0) {
    pushToast({ tone: 'warning', title: '至少保留一种启用语种' });
    return;
  }
  savingTenant.value = true;
  try {
    await updateTenantSettings({
      name: tenantForm.name.trim(),
      timezone: tenantForm.timezone,
      languages: tenantForm.languages,
      contact: tenantForm.contact.trim(),
    });
    await Promise.all([hydrateSession(true), ensureGlobalOptions(true).catch(() => null)]);
    await loadTenant();
    pushToast({
      tone: 'success',
      title: '企业设置已保存',
      description: '企业默认时区影响后续计划排期的录入解释，不会移动历史已确定的发放时刻。',
    });
  } catch (err) {
    const f = formatErrorMessage(err);
    pushToast({
      tone: 'danger',
      title: '保存企业设置失败',
      description: f.message,
      traceId: f.traceId,
    });
  } finally {
    savingTenant.value = false;
  }
}

onMounted(() => {
  void loadProfile();
  void loadTenant();
});
</script>

<template>
  <div>
    <PageHeader
      title="账户与企业设置"
      subtitle="工号、工作语言、岗位与服务设备由组织管理员维护；个人可调整显示时区与登录密码"
      code="A01-04"
    />

    <div class="settings-grid">
      <section class="surface-card card-pad">
        <h2 class="section-title">个人档案（只读属性）</h2>
        <ErrorBanner
          v-if="profileState.phase.value === 'error' && profileState.error.value"
          :message="profileState.error.value.message"
          :code="profileState.error.value.code"
          :trace-id="profileState.error.value.traceId"
          @retry="loadProfile"
        />
        <dl v-else-if="profileState.data.value" class="kv-list">
          <div class="kv-row">
            <dt>所属企业</dt>
            <dd>
              {{ user?.tenantName }}
              <span class="mono muted">({{ user?.tenantCode }})</span>
              <span class="muted">
                · 企业时区 {{ resolveTenantTimezone(user?.tenantTimezone) }}</span
              >
            </dd>
          </div>
          <div class="kv-row">
            <dt>姓名与工号</dt>
            <dd>
              {{ profileState.data.value.name }}
              <span class="mono muted">({{ profileState.data.value.employeeNo }})</span>
            </dd>
          </div>
          <div class="kv-row">
            <dt>账号与在岗状态</dt>
            <dd class="badge-group">
              <StatusBadge
                :label="formatStatusBadge(profileState.data.value.status).label"
                :tone="formatStatusBadge(profileState.data.value.status).tone"
              />
              <StatusBadge
                :label="profileState.data.value.employed ? '在岗' : '离职'"
                :tone="profileState.data.value.employed ? 'success' : 'danger'"
              />
            </dd>
          </div>
          <div class="kv-row">
            <dt>主部门与岗位</dt>
            <dd>{{ profileState.data.value.department }} · {{ profileState.data.value.job }}</dd>
          </div>
          <div class="kv-row">
            <dt>地区与直属主管</dt>
            <dd>
              {{ profileState.data.value.region || '未设置' }} ·
              {{ profileState.data.value.manager || '未指定' }}
            </dd>
          </div>
          <div class="kv-row">
            <dt>工作语言</dt>
            <dd>{{ formatLanguageLabel(profileState.data.value.language) }}</dd>
          </div>
          <div class="kv-row">
            <dt>服务设备范围</dt>
            <dd>{{ profileState.data.value.devices.join('、') || '未登记' }}</dd>
          </div>
          <div class="kv-row">
            <dt>已分配角色</dt>
            <dd class="badge-group">
              <StatusBadge
                v-for="r in profileState.data.value.roles"
                :key="r"
                :label="formatRoleLabel(r)"
                tone="info"
                :show-icon="false"
              />
            </dd>
          </div>
        </dl>
      </section>

      <section class="surface-card card-pad">
        <h2 class="section-title">显示时区与修改密码</h2>
        <form class="form-stack" @submit.prevent="handleSaveProfile">
          <div>
            <label class="field-label" for="prof-tz">个人显示时区</label>
            <select id="prof-tz" v-model="profileForm.timezone" class="field-select">
              <option v-for="tz in timezoneOptions" :key="tz" :value="tz">{{ tz }}</option>
            </select>
            <div class="field-hint">
              仅影响列表与详情中的时间展示，不改变服务端记录的生效时刻；排期录入统一按企业时区（{{
                resolveTenantTimezone(user?.tenantTimezone)
              }}）解释。
            </div>
          </div>
          <div>
            <label class="field-label" for="prof-old-pwd">原密码（如需改密请填写）</label>
            <input
              id="prof-old-pwd"
              v-model="profileForm.oldPassword"
              type="password"
              autocomplete="current-password"
              class="field-input"
              placeholder="不修改密码可留空"
            />
          </div>
          <div>
            <label class="field-label" for="prof-new-pwd">新密码</label>
            <input
              id="prof-new-pwd"
              v-model="profileForm.password"
              type="password"
              autocomplete="new-password"
              class="field-input"
              placeholder="至少 10 位，包含字母与数字（留空保持不变）"
            />
          </div>
          <div v-if="profileForm.password">
            <label class="field-label" for="prof-confirm-pwd">确认新密码</label>
            <input
              id="prof-confirm-pwd"
              v-model="profileForm.confirmPassword"
              type="password"
              autocomplete="new-password"
              class="field-input"
              placeholder="再次输入新密码"
            />
            <div class="field-hint">
              修改密码后当前所有登录会话将立即注销，需使用新密码重新登录。
            </div>
          </div>
          <div>
            <button type="submit" class="btn btn-primary" :disabled="savingProfile">
              {{ savingProfile ? '正在保存…' : '保存个人设置' }}
            </button>
          </div>
        </form>
      </section>

      <section v-if="isAdmin" class="surface-card card-pad full-span">
        <h2 class="section-title">企业级默认设置（企业管理员）</h2>
        <ErrorBanner
          v-if="settingsState.phase.value === 'error' && settingsState.error.value"
          :message="settingsState.error.value.message"
          :code="settingsState.error.value.code"
          :trace-id="settingsState.error.value.traceId"
          @retry="loadTenant"
        />
        <form v-else class="tenant-form" @submit.prevent="handleSaveTenant">
          <div>
            <label class="field-label" for="t-name"
              >企业名称 <span class="field-required">*</span></label
            >
            <input id="t-name" v-model="tenantForm.name" class="field-input" maxlength="100" />
          </div>
          <div>
            <label class="field-label" for="t-tz"
              >企业默认时区 <span class="field-required">*</span></label
            >
            <select id="t-tz" v-model="tenantForm.timezone" class="field-select">
              <option v-for="tz in timezoneOptions" :key="tz" :value="tz">{{ tz }}</option>
            </select>
            <div class="field-hint">
              作为分发批次计划生效时间、修订有效期与翻译截止时间的录入解释时区。
            </div>
          </div>
          <div>
            <label class="field-label" for="t-contact">主管联系人</label>
            <input
              id="t-contact"
              v-model="tenantForm.contact"
              class="field-input"
              maxlength="120"
              placeholder="姓名或联系方式（将在员工缺译提示等场景展示）"
            />
          </div>
          <div>
            <span class="field-label">启用语种（与企业语种字典同步）</span>
            <div class="check-row">
              <label v-for="lang in availableLanguages" :key="lang.code" class="check-item">
                <input
                  type="checkbox"
                  :checked="tenantForm.languages.includes(lang.code)"
                  @change="toggleTenantLang(lang.code)"
                />
                <span>{{ lang.label }}</span>
              </label>
            </div>
            <div class="field-hint">
              若某语种仍有在岗员工或未结翻译/分发任务占用，停用将被服务端拦截。
            </div>
          </div>
          <div class="full-span">
            <button type="submit" class="btn btn-primary" :disabled="savingTenant">
              {{ savingTenant ? '正在保存…' : '保存企业设置' }}
            </button>
          </div>
        </form>
      </section>
    </div>
  </div>
</template>

<style scoped>
.settings-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 18px;
}

.full-span {
  grid-column: 1 / -1;
}

.card-pad {
  padding: 20px;
}

.section-title {
  margin: 0 0 16px;
  font-size: 15.5px;
  font-weight: 600;
}

.kv-list {
  margin: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.kv-row {
  display: flex;
  align-items: baseline;
  gap: 12px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--border-subtle);
}

.kv-row:last-child {
  border-bottom: none;
  padding-bottom: 0;
}

.kv-row dt {
  width: 112px;
  flex-shrink: 0;
  font-size: 13px;
  color: var(--ink-muted);
}

.kv-row dd {
  margin: 0;
  font-size: 13.5px;
  color: var(--ink-primary);
}

.muted {
  color: var(--ink-muted);
}

.badge-group {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.form-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.tenant-form {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}

.check-row {
  display: flex;
  gap: 16px;
  flex-wrap: wrap;
  padding-top: 6px;
}

.check-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13.5px;
}

@media (max-width: 900px) {
  .settings-grid,
  .tenant-form {
    grid-template-columns: 1fr;
  }
}
</style>
