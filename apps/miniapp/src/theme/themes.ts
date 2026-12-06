/**
 * 视觉风格（主题）清单。
 *
 * 三套风格共用同一套页面结构和类名，区别只在样式令牌（src/styles/tokens.css）。
 * 这里的颜色是导航栏、tabBar、窗口背景用的——它们是原生组件，CSS 管不到，
 * 只能通过 uni API 设置（见 theme/useTheme.ts），所以取值必须和 tokens.css 里对应主题保持一致。
 */

export type ThemeId = 'dawn' | 'night' | 'blueprint'

export interface ThemeMeta {
  id: ThemeId
  /** 名称 */
  name: string
  /** 一句话描述，「我的档案」里的风格切换用 */
  tagline: string
  /** 是否深色风格 */
  dark: boolean
  /** 页面 / 窗口背景 */
  pageBg: string
  /** 导航栏背景和文字颜色（文字只支持黑、白） */
  navBg: string
  navFrontColor: '#ffffff' | '#000000'
  /** 原生 tabBar */
  tabColor: string
  tabSelectedColor: string
  tabBg: string
  /** tabBar 顶部细线：black 是深色线，white 是浅色线 */
  tabBorderStyle: 'black' | 'white'
}

export const THEMES: ThemeMeta[] = [
  {
    id: 'dawn',
    name: '晨光',
    tagline: '轻盈亲和 · 柔和浅色',
    dark: false,
    pageBg: '#F5F4EF',
    navBg: '#F5F4EF',
    navFrontColor: '#000000',
    tabColor: '#9AA19D',
    tabSelectedColor: '#17A66B',
    tabBg: '#FFFFFF',
    tabBorderStyle: 'white',
  },
  {
    id: 'night',
    name: '夜训',
    tagline: '深色力量感 · 高对比',
    dark: true,
    pageBg: '#0A0B0D',
    navBg: '#0A0B0D',
    navFrontColor: '#ffffff',
    tabColor: '#6F7681',
    tabSelectedColor: '#C6F432',
    tabBg: '#0E1013',
    tabBorderStyle: 'black',
  },
  {
    id: 'blueprint',
    name: '蓝图',
    tagline: '专业克制 · 清爽利落',
    dark: false,
    pageBg: '#F2F5F9',
    navBg: '#F2F5F9',
    navFrontColor: '#000000',
    tabColor: '#8393A7',
    tabSelectedColor: '#1F56E8',
    tabBg: '#FFFFFF',
    tabBorderStyle: 'black',
  },
]

export const DEFAULT_THEME: ThemeId = 'dawn'

export function isThemeId(value: unknown): value is ThemeId {
  return THEMES.some((t) => t.id === value)
}
