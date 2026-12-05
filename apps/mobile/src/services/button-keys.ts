import {onMounted, onUnmounted} from 'vue';

/** uni-app renders H5 buttons as custom elements without native keyboard activation. */
export function useButtonKeys(selector: string) {
  // #ifdef H5
  function activate(event: KeyboardEvent) {
    if (event.defaultPrevented || event.isComposing || event.altKey || event.ctrlKey || event.metaKey) return;
    if (event.key !== 'Enter' && event.key !== ' ') return;
    const button = document.activeElement;
    if (!(button instanceof HTMLElement) || button !== event.target || !button.matches(selector)) return;
    event.preventDefault();
    if (!event.repeat && !button.hasAttribute('disabled')) button.click();
  }
  onMounted(() => document.addEventListener('keydown', activate, true));
  onUnmounted(() => document.removeEventListener('keydown', activate, true));
  // #endif
}
