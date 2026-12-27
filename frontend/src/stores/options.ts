import { computed, reactive } from 'vue';
import { fetchGlobalOptions } from '@/api/home';
import type { GlobalOptions } from '@/types/domain';

interface OptionsState {
  data: GlobalOptions | null;
  loading: boolean;
  loaded: boolean;
}

const state = reactive<OptionsState>({
  data: null,
  loading: false,
  loaded: false,
});

let revision = 0;
let inflight: Promise<GlobalOptions> | null = null;

export async function ensureGlobalOptions(force = false): Promise<GlobalOptions> {
  if (state.loaded && state.data && !force) {
    return state.data;
  }
  if (inflight && !force) {
    return inflight;
  }
  state.loading = true;
  const run = ++revision;
  inflight = fetchGlobalOptions()
    .then((res) => {
      if (run !== revision) throw new DOMException('已切换身份或请求', 'AbortError');
      state.data = res;
      state.loaded = true;
      return res;
    })
    .finally(() => {
      if (run !== revision) return;
      state.loading = false;
      inflight = null;
    });
  return inflight;
}

export function clearGlobalOptions(): void {
  revision++;
  state.data = null;
  state.loaded = false;
  state.loading = false;
  inflight = null;
}

export function useGlobalOptions() {
  return {
    options: computed(() => state.data),
    loading: computed(() => state.loading),
    loaded: computed(() => state.loaded),
    ensureGlobalOptions,
    clearGlobalOptions,
  };
}
