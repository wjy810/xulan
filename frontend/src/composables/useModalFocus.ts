import { nextTick, onBeforeUnmount, useTemplateRef, watch } from 'vue';

const stack: HTMLElement[] = [];
const controls =
  'a[href],button:not(:disabled),input:not([type="hidden"]):not(:disabled),select:not(:disabled),textarea:not(:disabled),iframe,[tabindex]:not([tabindex="-1"])';
let scrollBefore = '';

/** Only the top dialog consumes Escape and Tab. Nested confirmations return to their parent. */
export function useModalFocus(open: () => boolean, close: () => void, initial: string) {
  const root = useTemplateRef<HTMLElement>('modal');
  let previous: HTMLElement | null = null;
  let current: HTMLElement | null = null;
  let sequence = 0;

  function keydown(event: KeyboardEvent) {
    if (!current || current !== stack.at(-1) || event.isComposing) return;
    if (event.key === 'Escape') {
      event.preventDefault();
      event.stopImmediatePropagation();
      close();
    } else if (event.key === 'Tab') {
      const list = Array.from(current.querySelectorAll<HTMLElement>(controls)).filter(
        (el) =>
          el.tabIndex >= 0 &&
          el.getClientRects().length &&
          getComputedStyle(el).visibility !== 'hidden',
      );
      const index = list.indexOf(document.activeElement as HTMLElement);
      const focusedInside =
        current.contains(document.activeElement) && current !== document.activeElement;
      if (
        !list.length ||
        (index === -1 && !focusedInside) ||
        (event.shiftKey ? index === 0 : index === list.length - 1)
      ) {
        event.preventDefault();
        (list[event.shiftKey ? list.length - 1 : 0] ?? current).focus();
      }
    }
  }

  function detach() {
    sequence++;
    if (!current) return;
    const old = previous;
    const wasTop = current === stack.at(-1);
    const index = stack.indexOf(current);
    if (index >= 0) stack.splice(index, 1);
    document.removeEventListener('keydown', keydown, true);
    current = null;
    previous = null;
    if (!stack.length) document.body.style.overflow = scrollBefore;
    if (wasTop)
      void nextTick(() => {
        const parent = stack.at(-1);
        if (old?.isConnected && (!parent || parent.contains(old)))
          old.focus({ preventScroll: true });
        else if (parent && !parent.contains(document.activeElement))
          parent.focus({ preventScroll: true });
      });
  }

  watch(
    open,
    async (visible) => {
      if (!visible) {
        detach();
        return;
      }
      previous = document.activeElement instanceof HTMLElement ? document.activeElement : null;
      const ticket = ++sequence;
      await nextTick();
      if (!open() || sequence !== ticket || !root.value) return;
      current = root.value;
      if (!stack.length) {
        scrollBefore = document.body.style.overflow;
        document.body.style.overflow = 'hidden';
      }
      stack.push(current);
      document.addEventListener('keydown', keydown, true);
      (current.querySelector<HTMLElement>(initial) ?? current).focus({ preventScroll: true });
    },
    { immediate: true },
  );
  onBeforeUnmount(detach);
  return root;
}
