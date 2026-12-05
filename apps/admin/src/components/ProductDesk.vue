<script setup lang="ts">
import {computed,ref} from 'vue';
import {ElMessage} from 'element-plus';
import {money,serviceLabels,type Game,type Product,type ProductUpdate} from '@stellar/core';
import {api,useStaff} from '../store';

const props=defineProps<{products:Product[];games:Game[]}>();
const emit=defineEmits<{saved:[product:Product]}>();
const staff=useStaff();
const filter=ref('all'), editing=ref<Product|null>(null), dialog=ref(false), saving=ref(false), error=ref('');
const form=ref({title:'',description:'',price:'',task:''});
const gameName=(id:string)=>props.games.find(g=>g.id===id)?.name||id;
const visible=computed(()=>props.products.filter(p=>filter.value==='all'||p.active===(filter.value==='active')));
function edit(product:Product){
  editing.value={...product};
  form.value={title:product.title,description:product.description,price:(product.price/100).toFixed(2),task:product.task};
  error.value='';
  dialog.value=true;
}
async function update(product:Product,changes:ProductUpdate){
  if(saving.value)return;
  const session=staff.session;
  saving.value=true;
  try{
    const saved=await api.updateProduct(product.id,changes);
    if(staff.session!==session)return;
    emit('saved',saved);
    dialog.value=false;
    ElMessage.success(changes.active===undefined?'商品资料已保存':changes.active?'商品已上架':'商品已下架');
  }catch(e){
    const message=e instanceof Error?e.message:'商品更新失败，请重试';
    if(dialog.value)error.value=message;else ElMessage.error(message);
  }finally{saving.value=false;}
}
async function submit(){
  const original=editing.value;
  if(!original||saving.value)return;
  const title=form.value.title.trim(),description=form.value.description.trim(),task=form.value.task.trim(),priceText=form.value.price.trim();
  const cents=Math.round(Number(priceText)*100);
  if(!title||title.length>40){error.value='商品名称须为 1 至 40 字';return;}
  if(!/^\d+(\.\d{1,2})?$/.test(priceText)||cents<100||cents>100000){error.value='单价范围为 1 至 1000 元，最多两位小数';return;}
  if(original.serviceType==='escort'&&!task){error.value='请填写约定任务';return;}
  const changes:ProductUpdate={};
  if(title!==original.title)changes.title=title;
  if(description!==original.description)changes.description=description;
  if(cents!==original.price)changes.price=cents;
  if(original.serviceType==='escort'&&task!==original.task)changes.task=task;
  if(!Object.keys(changes).length){dialog.value=false;return;}
  await update(original,changes);
}
function beforeClose(done:()=>void){if(!saving.value)done();}
</script>
<template>
  <section class="panel products-panel">
    <div class="table-tabs" aria-label="按上架状态筛选">
      <button v-for="item in [{id:'all',name:'全部商品'},{id:'active',name:'已上架'},{id:'inactive',name:'已下架'}]"
        :key="item.id" type="button" :class="{active:filter===item.id}" :aria-pressed="filter===item.id" @click="filter=item.id">{{item.name}}</button>
    </div>
    <el-table :data="visible" row-key="id" empty-text="暂无此状态的官方商品" class="clean-table">
      <el-table-column label="商品名称" min-width="190"><template #default="{row}"><div class="table-game"><strong>{{row.title}}</strong><small>{{gameName(row.gameId)}} · {{serviceLabels[row.serviceType as keyof typeof serviceLabels]}}</small></div></template></el-table-column>
      <el-table-column label="单价" width="140"><template #default="{row}"><span class="table-money">¥{{money(row.price)}} / {{row.serviceType==='hourly'?'小时':'份'}}</span></template></el-table-column>
      <el-table-column label="状态" width="90"><template #default="{row}"><span class="status-badge" :class="{serving:row.active}">{{row.active?'已上架':'已下架'}}</span></template></el-table-column>
      <el-table-column label="操作" width="136" fixed="right"><template #default="{row}">
        <el-button link type="primary" :disabled="saving" @click="edit(row)">编辑</el-button>
        <el-popconfirm v-if="row.active" :title="'下架「'+row.title+'」？下架后用户无法再购买。'" :width="240"
          confirm-button-text="下架" cancel-button-text="取消" @confirm="update(row,{active:false})">
          <template #reference><el-button link :disabled="saving">下架</el-button></template>
        </el-popconfirm>
        <el-button v-else link :disabled="saving" @click="update(row,{active:true})">上架</el-button>
      </template></el-table-column>
    </el-table>
  </section>
  <el-dialog v-model="dialog" title="编辑商品" width="480px" :before-close="beforeClose" :close-on-click-modal="false">
    <el-form v-if="editing" label-position="top" @submit.prevent="submit">
      <p class="product-context">{{gameName(editing.gameId)}} · {{serviceLabels[editing.serviceType]}}</p>
      <el-form-item label="商品名称" for="club-product-title"><el-input id="club-product-title" v-model="form.title" maxlength="40"/></el-form-item>
      <el-form-item :label="editing.serviceType==='hourly'?'每小时单价（元）':'每份单价（元）'" for="club-product-price">
        <el-input id="club-product-price" v-model="form.price" inputmode="decimal"/>
      </el-form-item>
      <el-form-item label="商品说明" for="club-product-description"><el-input id="club-product-description" v-model="form.description" type="textarea" maxlength="200" :rows="3" show-word-limit/></el-form-item>
      <el-form-item v-if="editing.serviceType==='escort'" label="约定任务" for="club-product-task"><el-input id="club-product-task" v-model="form.task" type="textarea" maxlength="200" :rows="2" show-word-limit/></el-form-item>
      <p v-if="error" role="alert" class="product-error">{{error}}</p>
      <div class="product-actions"><el-button :disabled="saving" @click="dialog=false">取消</el-button><el-button type="primary" native-type="submit" :loading="saving">保存</el-button></div>
    </el-form>
  </el-dialog>
</template>
<style scoped>
.product-actions{display:flex;justify-content:flex-end;margin-top:22px}
.product-context{margin:0 0 18px;color:var(--club-secondary)}
.product-error{font-size:13px;color:var(--club-danger)}
.products-panel{min-width:0;overflow:hidden}
</style>
