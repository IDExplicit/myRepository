/**
 * 视觉风格（主题）的读取、切换，以及把原生的导航栏 / tabBar / 窗口背景刷成当前风格。
 *
 * 页面的最外层 view 用 :class="themeClass"（得到 "app theme-xxx"），样式令牌（src/styles/tokens.css）
 * 就从那里沿着节点树继承下去。导航栏、tabBar 是原生组件，CSS 管不到，只能在每个页面 onShow 时用 uni API 设置。
 */

import { computed, ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import { STORAGE_KEYS } from '@/config'
import { DEFAULT_THEME, THEMES, isThemeId } from './themes'
import { TAB_ICONS } from './tabIcons'
import type { ThemeId, ThemeMeta } from './themes'

/** 所有页面共用的一份当前风格 */
const current = ref<ThemeId>(readStored())

function readStored(): ThemeId {
  try {
    const value = uni.getStorageSync(STORAGE_KEYS.theme)
    return isThemeId(value) ? value : DEFAULT_THEME
  } catch {
    return DEFAULT_THEME
  }
}

markDocumentRoot()

export function getTheme(): ThemeMeta {
  return THEMES.find((t) => t.id === current.value) || THEMES[0]
}

/** 这些原生接口各平台的支持程度不一样（H5 就没有 setBackgroundColor），不支持就跳过，不能打断页面的 onShow */
function safeCall(fn: () => void) {
  try {
    fn()
  } catch {
    // 这个平台没有这个接口
  }
}

/** 把导航栏、窗口背景、tabBar 刷成当前风格。tabBar 只在 tab 页上有，在别的页面上设置会失败，忽略即可 */
export function applyThemeChrome(): void {
  const theme = getTheme()
  const ignore = { fail: () => {} }
  safeCall(() =>
    uni.setNavigationBarColor({
      frontColor: theme.navFrontColor,
      backgroundColor: theme.navBg,
      animation: { duration: 0, timingFunc: 'linear' },
      ...ignore,
    }),
  )
  // H5 没有这个接口；页面底色由最外层 view 自己铺满
  if (typeof uni.setBackgroundColor === 'function') {
    safeCall(() =>
      uni.setBackgroundColor({
        backgroundColor: theme.pageBg,
        backgroundColorTop: theme.pageBg,
        backgroundColorBottom: theme.pageBg,
        ...ignore,
      }),
    )
  }
  safeCall(() =>
    uni.setTabBarStyle({
      color: theme.tabColor,
      selectedColor: theme.tabSelectedColor,
      backgroundColor: theme.tabBg,
      borderStyle: theme.tabBorderStyle,
      ...ignore,
    }),
  )
  const icons = TAB_ICONS[theme.id]
  icons.icon.forEach((iconPath, index) => {
    safeCall(() =>
      uni.setTabBarItem({
        index,
        iconPath,
        selectedIconPath: icons.active[index],
        ...ignore,
      }),
    )
  })
}

export function setTheme(id: ThemeId): void {
  current.value = id
  try {
    uni.setStorageSync(STORAGE_KEYS.theme, id)
  } catch {
    // 存不进去也不影响这次使用
  }
  applyThemeChrome()
  markDocumentRoot()
}

/**
 * H5 上把风格类名也挂到 <html> 上：页面根节点（page）在页面结构的外面，
 * 拿不到页面里那个 view 上的令牌，这样它才能按风格换底色。
 */
function markDocumentRoot(): void {
  // #ifdef H5
  if (typeof document === 'undefined') return
  const root = document.documentElement
  THEMES.forEach((t) => root.classList.remove(`theme-${t.id}`))
  root.classList.add(`theme-${current.value}`)
  // #endif
}

/**
 * 页面里用：返回根节点的 class，并在页面 onShow 时刷一遍原生导航栏 / tabBar。
 * 必须在页面的 setup 里调用（内部注册了 onShow）。
 */
export function useTheme() {
  onShow(applyThemeChrome)
  return {
    themeId: computed(() => current.value),
    themeClass: computed(() => `app theme-${current.value}`),
    themes: THEMES,
    setTheme,
    /** 页面底色和是否深色：小程序上给 page-meta 用（下拉刷新露出的底色、加载点的颜色是页面级的） */
    pageBg: computed(() => getTheme().pageBg),
    dark: computed(() => getTheme().dark),
  }
}
