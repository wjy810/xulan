import { onBeforeUnmount, onMounted, type Ref } from 'vue';
import { onBeforeRouteLeave } from 'vue-router';

/**
 * 表单未保存离开守卫（符合 requirements.md 2.1 节表单约束）。
 */
export function useUnsavedGuard(
  isDirty: Ref<boolean>,
  message = '当前表单存在未保存的修改，确定放弃修改并离开吗？',
) {
  const handleBeforeUnload = (event: BeforeUnloadEvent) => {
    if (!isDirty.value) return;
    event.preventDefault();
    event.returnValue = message;
  };

  onMounted(() => {
    window.addEventListener('beforeunload', handleBeforeUnload);
  });

  onBeforeUnmount(() => {
    window.removeEventListener('beforeunload', handleBeforeUnload);
  });

  onBeforeRouteLeave(() => {
    if (!isDirty.value) return true;
    return window.confirm(message);
  });
}
