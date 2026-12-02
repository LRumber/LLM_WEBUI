<script setup lang="ts">
defineProps<{ text: string }>()
</script>

<template>
  <article class="message user" aria-label="报告生成指令">
    <div class="message-column">
      <div class="message-body">
        <div class="user-message-text">{{ text }}</div>
      </div>
    </div>
  </article>
</template>
