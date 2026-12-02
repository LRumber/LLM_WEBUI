<script setup lang="ts">
import { computed, ref } from 'vue'
import { ArrowLeft, ArrowUpRight, Bot, FileText, Search } from 'lucide-vue-next'
import { reportAgentPath } from './reportSkill'

const { returnTo = '/app' } = defineProps<{ returnTo?: string }>()

const agents = [
  {
    id: 'thermal-report',
    name: '试验报告助手',
    description: '填写试验信息、生成 Word 报告，在同一对话中继续查询和分析试验数据。',
    category: '试验与报告',
    href: reportAgentPath,
    icon: FileText,
  },
]
const keyword = ref('')
const visible = computed(() => {
  const query = keyword.value.trim().toLowerCase()
  return agents.filter(agent => [agent.name, agent.description, agent.category].some(value => value.toLowerCase().includes(query)))
})
</script>

<template>
  <main class="agents-page">
    <nav class="agents-nav" aria-label="工作台导航">
      <a :href="returnTo"><ArrowLeft :size="17" />返回工作台</a>
      <a href="/app/workshop">MCP 工具<ArrowUpRight :size="15" /></a>
    </nav>
    <header class="agents-heading">
      <span class="agents-badge"><Bot :size="17" /> 智能工坊</span>
      <h1>智能体</h1>
      <p>选择一个智能体，打开它的工作区并开始对话。</p>
    </header>
    <div class="agents-toolbar">
      <span>全部智能体 <small>{{ visible.length }}</small></span>
      <label class="agents-search">
        <Search :size="17" />
        <input v-model="keyword" type="search" aria-label="搜索智能体" placeholder="搜索智能体" />
      </label>
    </div>
    <div v-if="visible.length" class="agents-grid">
      <a v-for="item in visible" :key="item.id" :href="item.href" class="agent-card">
        <div class="agent-summary">
          <span class="agent-icon"><component :is="item.icon" :size="23" /></span>
          <div><h2>{{ item.name }}</h2><span class="agent-category">{{ item.category }}</span></div>
        </div>
        <p>{{ item.description }}</p>
        <span class="agent-open">进入工作区 <ArrowUpRight :size="15" /></span>
      </a>
    </div>
    <p v-else class="agents-empty">没有找到匹配的智能体。</p>
  </main>
</template>

<style scoped>
.agents-page { max-width: 1160px; height: 100dvh; overflow-y: auto; margin: 0 auto; padding: 30px 28px 56px; color: #172a43; }
.agents-nav, .agents-toolbar, .agent-open, .agent-summary { display: flex; align-items: center; }
.agents-nav { justify-content: space-between; }
.agents-nav a { color: #286199; display: inline-flex; align-items: center; gap: 7px; text-decoration: none; font-size: 14px; }
.agents-heading { margin: 25px 0 24px; padding: 25px 26px; border: 1px solid #dce8ee; border-radius: 16px; background: linear-gradient(115deg,#edf7f5,#f3f7ff); }
.agents-badge { display: inline-flex; align-items: center; gap: 6px; color: #1e756b; font-size: 13px; }
.agents-heading h1 { margin: 7px 0 5px; font-size: 30px; }
.agents-heading p { margin: 0; color: #53677b; font-size: 14px; }
.agents-toolbar { justify-content: space-between; gap: 10px; flex-wrap: wrap; margin-bottom: 15px; font-size: 14px; font-weight: 600; }
.agents-toolbar small { padding: 2px 7px; margin-left: 4px; border-radius: 10px; background: #eaf1f6; color: #436078; }
.agents-search { display: inline-flex; align-items: center; gap: 8px; color: #526b81; padding: 7px 10px; background: #fff; border: 1px solid #d9e4ed; border-radius: 8px; }
.agents-search input { border: 0; background: transparent; font: inherit; color: #253f55; width: min(35vw, 190px); }
.agents-grid { display: grid; gap: 14px; grid-template-columns: repeat(auto-fill, minmax(min(100%, 278px), 1fr)); }
.agent-card { display: flex; flex-direction: column; min-height: 162px; gap: 12px; padding: 17px; border: 1px solid #dbe6ed; border-radius: 14px; background: #fff; text-decoration: none; color: inherit; transition: border-color .15s, box-shadow .15s; }
.agent-card:hover, .agent-card:focus-visible { border-color: #6aa89e; box-shadow: 0 4px 14px #24465f12; }
.agent-summary { gap: 10px; }
.agent-icon { display: grid; place-items: center; width: 44px; height: 44px; border-radius: 12px; background: #e4f4ef; color: #177663; }
.agent-summary h2 { margin: 0 0 2px; font-size: 17px; }
.agent-category { color: #5d7485; font-size: 12px; }
.agent-card p { margin: 0; color: #506474; line-height: 1.55; font-size: 14px; }
.agent-open { gap: 5px; margin-top: auto; color: #167060; font-weight: 600; font-size: 13px; }
.agents-empty { color: #53677b; }
@media (max-width: 600px) { .agents-page { padding: 22px 16px 40px; } .agents-heading { padding: 20px; } }
</style>
