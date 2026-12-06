<script setup lang="ts">
import { ref, watch } from 'vue';
import { useButtonKeys } from '../services/button-keys';

defineOptions({options:{styleIsolation:'apply-shared'}});
const props=defineProps<{modelValue:number; max:number; unit:string; label:string; disabled:boolean}>();
const emit=defineEmits<{'update:modelValue':[number]}>();
const draft=ref(String(props.modelValue));
watch(()=>props.modelValue,value=>{draft.value=String(value);});
useButtonKeys('.checkout-step-button');

function setCount(value:number){
  const count=Math.min(props.max,Math.max(1,value));
  draft.value=String(count);
  emit('update:modelValue',count);
}
function input(event:Event){
  if(props.disabled)return;
  const value=(event as CustomEvent<{value:string}>).detail?.value??(event.target as HTMLInputElement|null)?.value??'';
  draft.value=value;
  if(/^\d+$/.test(value))setCount(Number(value));
}
function finish(){
  if(draft.value!==String(props.modelValue))draft.value=String(props.modelValue);
}
</script>

<template>
  <view class="checkout-stepper" role="group" :aria-label="label">
    <button class="checkout-step-button" role="button" tabindex="0" hover-class="club-pressed"
      :aria-label="'减少'+label" :disabled="disabled||modelValue<=1" @tap="setCount(modelValue-1)">
      <view class="step-icon" aria-hidden="true"/>
    </button>
    <view class="checkout-step-value">
      <input :value="draft" type="number" inputmode="numeric" class="checkout-count" :disabled="disabled" :maxlength="String(max).length"
        :aria-label="label+'（'+unit+'）'" @input="input" @blur="finish" @confirm="finish"/>
      <text class="checkout-step-unit">{{unit}}</text>
    </view>
    <button class="checkout-step-button" role="button" tabindex="0" hover-class="club-pressed"
      :aria-label="'增加'+label" :disabled="disabled||modelValue>=max" @tap="setCount(modelValue+1)">
      <view class="step-icon step-plus" aria-hidden="true"/>
    </button>
  </view>
</template>

<style scoped>
.checkout-stepper { display: flex; flex: 0 0 auto; align-items: center; gap: 5px; }
.checkout-step-button { display: flex; box-sizing: border-box; flex: 0 0 44px; width: 44px; height: 44px; align-items: center; justify-content: center; margin: 0; padding: 0; border: 1px solid var(--club-border); border-radius: 9px; background: var(--club-raised); color: var(--club-text); line-height: 1; }
.checkout-step-button[disabled] { color: var(--club-muted); background: var(--club-surface); opacity: .7; }
.checkout-step-button::after { border: 0; }
.step-icon { position: relative; display: block; width: 14px; height: 2px; border-radius: 2px; background: currentColor; }
.step-plus::before { position: absolute; top: -6px; left: 6px; width: 2px; height: 14px; border-radius: 2px; background: currentColor; content: ''; }
.checkout-step-value { display: flex; align-items: center; justify-content: center; min-height: 44px; gap: 2px; }
.checkout-count { width: 2.2em; height: 44px; text-align: center; font-size: 16px; font-weight: 600; font-variant-numeric: tabular-nums; color: var(--club-text); }
.checkout-step-unit { color: var(--club-secondary); font-size: 12px; white-space: nowrap; }
.checkout-step-button:focus-visible,.checkout-count:focus-within { outline: 2px solid var(--club-primary); outline-offset: 2px; }
</style>
