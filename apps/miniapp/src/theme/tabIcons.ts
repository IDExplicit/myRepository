/**
 * 原生 tabBar 的图标地址（每套风格一组，顺序和 pages.json 的 tabBar.list 一致）。
 *
 * 用 import 取地址：H5 构建后文件名会变（小图直接内联），小程序端是 /static 下的路径。
 * 不能直接写 'static/…' 这种相对路径——H5 会把它当成相对当前页面，取不到图。
 */
import type { ThemeId } from './themes'

import dawnHome from '@/static/tabbar/dawn/home.png'
import dawnHomeActive from '@/static/tabbar/dawn/home-active.png'
import dawnDumbbell from '@/static/tabbar/dawn/dumbbell.png'
import dawnDumbbellActive from '@/static/tabbar/dawn/dumbbell-active.png'
import dawnUser from '@/static/tabbar/dawn/user.png'
import dawnUserActive from '@/static/tabbar/dawn/user-active.png'

import nightHome from '@/static/tabbar/night/home.png'
import nightHomeActive from '@/static/tabbar/night/home-active.png'
import nightDumbbell from '@/static/tabbar/night/dumbbell.png'
import nightDumbbellActive from '@/static/tabbar/night/dumbbell-active.png'
import nightUser from '@/static/tabbar/night/user.png'
import nightUserActive from '@/static/tabbar/night/user-active.png'

import blueprintHome from '@/static/tabbar/blueprint/home.png'
import blueprintHomeActive from '@/static/tabbar/blueprint/home-active.png'
import blueprintDumbbell from '@/static/tabbar/blueprint/dumbbell.png'
import blueprintDumbbellActive from '@/static/tabbar/blueprint/dumbbell-active.png'
import blueprintUser from '@/static/tabbar/blueprint/user.png'
import blueprintUserActive from '@/static/tabbar/blueprint/user-active.png'

export const TAB_ICONS: Record<ThemeId, { icon: string[]; active: string[] }> = {
  dawn: {
    icon: [dawnHome, dawnDumbbell, dawnUser],
    active: [dawnHomeActive, dawnDumbbellActive, dawnUserActive],
  },
  night: {
    icon: [nightHome, nightDumbbell, nightUser],
    active: [nightHomeActive, nightDumbbellActive, nightUserActive],
  },
  blueprint: {
    icon: [blueprintHome, blueprintDumbbell, blueprintUser],
    active: [blueprintHomeActive, blueprintDumbbellActive, blueprintUserActive],
  },
}
