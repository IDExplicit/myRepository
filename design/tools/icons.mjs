/**
 * 图标源文件：24×24 网格、描边 2、圆头圆角（风格同 Feather）。
 *
 * 运行 `node design/tools/icons.mjs` 会重新生成两样东西：
 *   - apps/miniapp/src/styles/icons.css       页面里用的图标（CSS mask，颜色跟随 color，自动适配三套风格）
 *   - apps/miniapp/src/static/tabbar/<主题>/*.png  原生 tabBar 的图标（原生 tabBar 只认图片，每套风格一组）
 *
 * PNG 光栅化要用到 @resvg/resvg-js：在 design/tools 下执行 `npm install`（只是设计工具的依赖，不进 App）。
 * 只改页面图标、不需要重新生成 PNG 时，加 `--css-only`。
 *
 * 需要 Node 22.18 及以上（直接 import 了 src/theme/themes.ts 里的 tabBar 配色）。
 */
import { mkdirSync, writeFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const root = resolve(here, '../..')
const miniapp = resolve(root, 'apps/miniapp/src')

/**
 * 图标定义。默认是描边图标；fill: true 表示实心。
 * stroke 可以单独调粗细（细一点的图标在 16px 下更清楚）。
 */
const ICONS = {
  // ---- 导航 ----
  home: '<path d="M3 10.5 12 3l9 7.5"/><path d="M5 9.5V21h14V9.5"/><path d="M9.5 21v-6h5v6"/>',
  user: '<circle cx="12" cy="8" r="4"/><path d="M4 21c0-4 3.6-6.5 8-6.5s8 2.5 8 6.5"/>',
  'arrow-right': '<path d="M5 12h14"/><path d="m12 5 7 7-7 7"/>',
  'arrow-up': '<path d="M12 19V5"/><path d="m5 12 7-7 7 7"/>',
  'chevron-right': '<path d="m9 18 6-6-6-6"/>',
  'chevron-left': '<path d="m15 18-6-6 6-6"/>',
  'chevron-down': '<path d="m6 9 6 6 6-6"/>',
  plus: '<path d="M12 5v14"/><path d="M5 12h14"/>',
  minus: '<path d="M5 12h14"/>',
  x: '<path d="M18 6 6 18"/><path d="m6 6 12 12"/>',
  check: '<path d="M20 6 9 17l-5-5"/>',
  more: { fill: true, body: '<circle cx="5" cy="12" r="1.8"/><circle cx="12" cy="12" r="1.8"/><circle cx="19" cy="12" r="1.8"/>' },

  // ---- 功能入口 ----
  edit: '<path d="M12 20h9"/><path d="M16.5 3.5a2.12 2.12 0 0 1 3 3L7 19l-4 1 1-4Z"/>',
  chat: '<path d="M21 11.5a8.5 8.5 0 0 1-8.5 8.5 8.4 8.4 0 0 1-3.8-.9L3 21l1.9-5.7a8.4 8.4 0 0 1-.9-3.8A8.5 8.5 0 0 1 12.5 3h.5a8.5 8.5 0 0 1 8 8.5Z"/>',
  camera: '<path d="M4 7h3l2-3h6l2 3h3a1 1 0 0 1 1 1v11a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V8a1 1 0 0 1 1-1Z"/><circle cx="12" cy="13" r="4"/>',
  image: '<rect x="3" y="4" width="18" height="16" rx="2"/><circle cx="8.5" cy="9.5" r="1.5"/><path d="m21 15-5-5-11 10"/>',
  scan: '<path d="M3 8V5a2 2 0 0 1 2-2h3"/><path d="M16 3h3a2 2 0 0 1 2 2v3"/><path d="M21 16v3a2 2 0 0 1-2 2h-3"/><path d="M8 21H5a2 2 0 0 1-2-2v-3"/><path d="M7 12h10"/>',
  dumbbell: '<path d="M6.5 7v10"/><path d="M17.5 7v10"/><path d="M3 9v6"/><path d="M21 9v6"/><path d="M6.5 12h11"/>',
  calendar: '<rect x="3" y="5" width="18" height="16" rx="2"/><path d="M16 3v4"/><path d="M8 3v4"/><path d="M3 10h18"/>',
  history: '<path d="M3 12a9 9 0 1 0 2.6-6.4"/><path d="M3 4v5h5"/><path d="M12 7v5l3 2"/>',
  refresh: '<path d="M21 12a9 9 0 1 1-2.6-6.4"/><path d="M21 4v5h-5"/>',
  list: '<path d="M8 6h13"/><path d="M8 12h13"/><path d="M8 18h13"/><path d="M3 6h.01"/><path d="M3 12h.01"/><path d="M3 18h.01"/>',
  layers: '<path d="m12 3 9 5-9 5-9-5 9-5Z"/><path d="m3 12.5 9 5 9-5"/><path d="m3 17 9 5 9-5"/>',
  'map-pin': '<path d="M20 10c0 6-8 12-8 12s-8-6-8-12a8 8 0 0 1 16 0Z"/><circle cx="12" cy="10" r="3"/>',
  ruler: '<path d="M3 8h18v8H3z"/><path d="M7 8v3"/><path d="M12 8v4"/><path d="M17 8v3"/>',
  repeat: '<path d="m17 2 4 4-4 4"/><path d="M3 11V9a4 4 0 0 1 4-4h14"/><path d="m7 22-4-4 4-4"/><path d="M21 13v2a4 4 0 0 1-4 4H3"/>',
  trending: '<path d="m22 7-8.5 8.5-5-5L2 17"/><path d="M16 7h6v6"/>',
  trash: '<path d="M3 6h18"/><path d="M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6"/><path d="M9 6V4a1 1 0 0 1 1-1h4a1 1 0 0 1 1 1v2"/><path d="M10 11v6"/><path d="M14 11v6"/>',
  wifi: '<path d="M5 12.5a10 10 0 0 1 14 0"/><path d="M8.5 16a5 5 0 0 1 7 0"/><path d="M12 19.5h.01"/>',

  // ---- 训练数据 ----
  clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>',
  flame: '<path d="M12 22a7 7 0 0 0 7-7c0-2.1-1-4-2.6-5.6-.3 2-1.3 3.3-2.5 3.6.4-3.6-1-7.1-4-9.3-.1 3.1-1.1 4.7-2.5 6.3A7.2 7.2 0 0 0 5 15a7 7 0 0 0 7 7Z"/>',
  activity: '<path d="M22 12h-4l-3 9L9 3l-3 9H2"/>',
  target: '<circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="5"/><circle cx="12" cy="12" r="1"/>',
  zap: '<path d="M13 2 3 14h9l-1 8 10-12h-9l1-8Z"/>',
  heart: '<path d="M20.8 4.6a5.5 5.5 0 0 0-7.8 0L12 5.7l-1-1.1a5.5 5.5 0 0 0-7.8 7.8l1 1L12 21.2l7.8-7.8 1-1a5.5 5.5 0 0 0 0-7.8Z"/>',
  moon: '<path d="M21 12.8A9 9 0 1 1 11.2 3 7 7 0 0 0 21 12.8Z"/>',
  wind: '<path d="M3 8h11a3 3 0 1 0-3-3"/><path d="M3 12h15a3 3 0 1 1-3 3"/><path d="M3 16h6a2 2 0 1 1-2 2"/>',
  sparkles: {
    fill: true,
    body: '<path d="M11 2.5c.5 4.4 2.8 7 7.5 7.7-4.7.8-7 3.4-7.5 8.3-.6-4.9-2.9-7.5-7.5-8.3 4.6-.7 6.9-3.3 7.5-7.7Z"/><path d="M18.8 14.5c.3 2.3 1.4 3.6 3.7 4-2.3.4-3.4 1.7-3.7 4-.3-2.3-1.4-3.6-3.7-4 2.3-.4 3.4-1.7 3.7-4Z"/>',
  },

  // ---- 提示 ----
  alert: '<path d="M10.3 3.9 1.8 18a2 2 0 0 0 1.7 3h17a2 2 0 0 0 1.7-3L13.7 3.9a2 2 0 0 0-3.4 0Z"/><path d="M12 9v4"/><path d="M12 17h.01"/>',
  info: '<circle cx="12" cy="12" r="9"/><path d="M12 16v-4"/><path d="M12 8h.01"/>',
  shield: '<path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10Z"/>',
  wechat: {
    fill: true,
    body: '<path d="M9.5 3C5.4 3 2 5.7 2 9.1c0 1.9 1 3.6 2.6 4.7l-.7 2.2 2.5-1.3c.7.2 1.4.3 2.1.4a5.6 5.6 0 0 1-.2-1.5c0-3.3 3.1-6 7-6h.4C15 5 12.5 3 9.5 3Zm1.2 4.2a.9.9 0 1 1 0 1.8.9.9 0 0 1 0-1.8Zm-4.4 0a.9.9 0 1 1 0 1.8.9.9 0 0 1 0-1.8Z"/><path d="M15.3 9.2c-3.1 0-5.6 2-5.6 4.5s2.5 4.5 5.6 4.5c.6 0 1.2-.1 1.7-.2l2.2 1.1-.6-1.9a4.3 4.3 0 0 0 2.3-3.5c0-2.5-2.5-4.5-5.6-4.5Zm-2 2.6a.8.8 0 1 1 0 1.6.8.8 0 0 1 0-1.6Zm4 0a.8.8 0 1 1 0 1.6.8.8 0 0 1 0-1.6Z"/>',
  },
}

/** 原生 tabBar 的三个图标：顺序和 pages.json 的 tabBar.list 一致 */
const TABBAR_ICONS = ['home', 'dumbbell', 'user']

const tabThemes = (await import('../../apps/miniapp/src/theme/themes.ts')).THEMES
const cssOnly = process.argv.includes('--css-only')

/* ---------------- icons.css ---------------- */

function iconSvg(name, { color = '#000', padding = 0, canvas = 24, strokeWidth } = {}) {
  const def = ICONS[name]
  const fill = typeof def === 'string' ? false : def.fill === true
  const body = (typeof def === 'string' ? def : def.body).replace(/"/g, "'")
  const sw = strokeWidth ?? (fill ? 0 : 2)
  // 实心图标用 evenodd：路径里的「眼睛」这类小圆是和外圈同向的子路径，只有 evenodd 才会镂空
  const open = fill
    ? `fill='${color}' fill-rule='evenodd'`
    : `fill='none' stroke='${color}' stroke-width='${sw}' stroke-linecap='round' stroke-linejoin='round'`
  const inner = padding ? `<g transform='translate(${padding} ${padding})'>${body}</g>` : body
  return `<svg xmlns='http://www.w3.org/2000/svg' width='${canvas}' height='${canvas}' viewBox='0 0 ${canvas} ${canvas}'><g ${open}>${inner}</g></svg>`
}

/** data URI 里的特殊字符：只转义会破坏语法的几个，其余保留可读 */
function encodeDataUri(svg) {
  return svg.replace(/&/g, '%26').replace(/</g, '%3C').replace(/>/g, '%3E').replace(/#/g, '%23')
}

function buildCss() {
  const names = Object.keys(ICONS)
  const lines = []
  lines.push('/* 由 design/tools/icons.mjs 生成，不要手改。图标是 CSS mask：颜色跟随 color，自动适配三套风格。 */')
  lines.push('.ic {')
  lines.push('  display: inline-block;')
  lines.push('  flex-shrink: 0;')
  lines.push('  width: 20px;')
  lines.push('  height: 20px;')
  lines.push('  background-color: currentColor;')
  lines.push('  vertical-align: middle;')
  lines.push("  -webkit-mask: var(--svg) no-repeat 50% / contain;")
  lines.push('  mask: var(--svg) no-repeat 50% / contain;')
  lines.push('}')
  lines.push('.ic-sm { width: 16px; height: 16px; }')
  lines.push('.ic-lg { width: 24px; height: 24px; }')
  lines.push('.ic-xl { width: 32px; height: 32px; }')
  for (const name of names) {
    lines.push(`.ic-${name} { --svg: url("data:image/svg+xml,${encodeDataUri(iconSvg(name))}"); }`)
  }
  return lines.join('\n') + '\n'
}

const cssPath = resolve(miniapp, 'styles/icons.css')
writeFileSync(cssPath, buildCss())
console.log('written', cssPath)

/* ---------------- tabBar PNG ---------------- */

if (!cssOnly) {
  const { Resvg } = await import('@resvg/resvg-js')
  // 微信建议 81×81；图标占 2/3（24 格放在 36 的画布正中），四周留白
  const SIZE = 81
  for (const theme of tabThemes) {
    const dir = resolve(miniapp, 'static/tabbar', theme.id)
    mkdirSync(dir, { recursive: true })
    for (const name of TABBAR_ICONS) {
      for (const [suffix, color] of [
        ['', theme.tabColor],
        ['-active', theme.tabSelectedColor],
      ]) {
        const svg = iconSvg(name, { color, padding: 6, canvas: 36, strokeWidth: 2.1 })
        const png = new Resvg(svg, { fitTo: { mode: 'width', value: SIZE } }).render().asPng()
        writeFileSync(resolve(dir, `${name}${suffix}.png`), png)
      }
    }
    console.log('written', dir)
  }
}
