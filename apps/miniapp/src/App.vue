<script setup lang="ts">
import { onLaunch } from '@dcloudio/uni-app'
import { guardLogin } from '@/utils/auth'

onLaunch(() => {
  // 冷启动时未登录 → 直接进登录页（各页面 onShow 里还有兜底守卫）
  guardLogin()
})
</script>

<style>
/* ===== 全局样式 =====
 * 设计令牌和组件样式在 src/styles 下，和设计原型（design/prototypes）共用同一份文件。
 * 每个页面的最外层 view 带 .app .theme-xxx，令牌从那里继承下去；三套风格见 tokens.css。 */
@import './styles/tokens.css';
@import './styles/icons.css';
@import './styles/base.css';
@import './styles/components.css';
@import './styles/pages.css';

/* page 在页面根节点的外面。H5 上 useTheme.ts 会把风格类名挂到 <html> 上，这里就能拿到令牌；
 * 小程序上拿不到，走默认风格（晨光）的兜底值，运行时的窗口背景再由 useTheme.ts 按当前风格设置 */
page {
  background-color: var(--bg, #f5f4ef);
}

/* #ifdef H5 */
/* 桌面浏览器里调试时，把页面收在手机宽度里居中显示。小程序端没有这段 */
@media screen and (min-width: 768px) {
  uni-page-body,
  .app .bottom-bar,
  .app .chat-bar {
    width: 520px;
    max-width: 520px;
  }
  uni-page-body {
    margin: 0 auto;
  }
  /* 导航栏和 tabBar 真正固定定位的是里面那一层 div（外层的 uni-page-head / uni-tabbar 只是占位） */
  uni-page-head .uni-page-head,
  uni-tabbar .uni-tabbar,
  .app .bottom-bar,
  .app .chat-bar {
    left: 50% !important;
    right: auto !important;
    width: 520px;
    transform: translateX(-50%);
  }
}
/* #endif */
</style>
