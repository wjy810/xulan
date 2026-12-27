<script setup lang="ts">
import { ref, watch } from 'vue';
import { FileText, FileVideo, Image as ImageIcon, BookOpen, Files } from 'lucide-vue-next';
import { protectedContent } from '@/api/client';
import type { AssetItem } from '@/types/domain';
import { formatAssetType } from '@/utils/format';

const props = defineProps<{ item: AssetItem }>();
const icons = {
  MANUAL: BookOpen,
  IMAGE: ImageIcon,
  VIDEO: FileVideo,
  POLICY: FileText,
  OTHER: Files,
};
const src = ref('');
const failed = ref(false);

watch(
  () => props.item.thumbnailRevisionId,
  async (id, _, onCleanup) => {
    failed.value = false;
    src.value = '';
    if (!id) return;
    const abort = new AbortController();
    let local = '';
    onCleanup(() => {
      abort.abort();
      if (local) URL.revokeObjectURL(local);
    });
    try {
      const response = await protectedContent('/api/revisions/' + id + '/thumbnail', abort.signal);
      if (!response.ok || !response.headers.get('Content-Type')?.startsWith('image/'))
        throw new Error();
      const file = await response.blob();
      if (abort.signal.aborted) return;
      local = URL.createObjectURL(file);
      src.value = local;
    } catch {
      if (!abort.signal.aborted) failed.value = true;
    }
  },
  { immediate: true },
);
</script>
<template>
  <div class="cover">
    <img v-if="src && !failed" :src="src" alt="" @error="failed = true" />
    <template v-else>
      <component :is="icons[item.type]" :size="32" :stroke-width="1.5" />
      <span>{{
        failed
          ? '缩略图暂不可用'
          : item.thumbnailRevisionId
            ? '正在加载…'
            : formatAssetType(item.type)
      }}</span>
    </template>
  </div>
</template>
<style scoped>
.cover {
  aspect-ratio: 16/9;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 9px;
  color: var(--ink-muted);
  font-size: 12px;
  background: var(--bg-subtle);
  overflow: hidden;
}
.cover img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: contain;
}
</style>
