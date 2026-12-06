/**
 * 原型画廊：切换风格、切换页面、或把全部页面并排看。
 * 状态记在地址栏（?theme=&screen=&view=），方便把某个组合直接发给别人。
 */
;(function () {
  var THEMES = [
    {
      id: 'dawn',
      name: '晨光',
      tagline: '柔和 · 亲和',
      lead: '柔和的暖白底，清爽的绿。大圆角、柔阴影、胶囊按钮，留白多，看起来轻松。',
      points: [
        '和原来的绿色一脉相承，老用户不会有陌生感',
        '适合日常、高频地打开：信息不密集，一眼能找到「记一笔」',
        '作为默认风格；深色的「夜训」和更利落的「蓝图」可以在「我的档案 → 外观」里切换',
      ],
      palette: [
        ['背景', '#f5f4ef'],
        ['卡片', '#ffffff'],
        ['主色', '#17a66b'],
        ['强调', '#f2793b'],
        ['文字', '#1b1f1d'],
        ['次要文字', '#5c6461'],
      ],
    },
    {
      id: 'night',
      name: '夜训',
      tagline: '深色 · 力量感',
      lead: '近黑的底，荧光绿点缀。靠描边分层，数字大而重，像健身房里的仪表盘。',
      points: [
        '高对比，重量、组数这些数字最突出',
        '光线暗的健身房里不刺眼',
        '提醒条、量表在这套风格里颜色更鲜，安全提示不会被淹没',
      ],
      palette: [
        ['背景', '#0a0b0d'],
        ['卡片', '#141619'],
        ['主色', '#c6f432'],
        ['强调', '#57d3f2'],
        ['文字', '#f3f4f6'],
        ['次要文字', '#a6acb5'],
      ],
    },
    {
      id: 'blueprint',
      name: '蓝图',
      tagline: '清爽 · 专业',
      lead: '冷调的纸白，钴蓝。小圆角、细描边，信息排得紧凑，像一份严谨的训练档案。',
      points: [
        '表格、清单类的信息（组数、步骤、伤病）读起来最清楚',
        '三套里最「工具感」的一套，装饰最少',
        '强调色是蓝+橙，和常见的健身 App 区分得开',
      ],
      palette: [
        ['背景', '#f2f5f9'],
        ['卡片', '#ffffff'],
        ['主色', '#1f56e8'],
        ['强调', '#f2642e'],
        ['文字', '#0e1a2b'],
        ['次要文字', '#48596e'],
      ],
    },
  ]

  /** 页面顺序和说明（id 对应 screens.js 的键） */
  var SCREEN_LIST = [
    ['login', '登录', '微信一键登录；H5 端是开发者登录'],
    ['home', '首页', '本周数据、记一笔入口、问私教 / 识别器械、最近训练'],
    ['log', '记一笔', '一句话输入；点示例直接填入'],
    ['confirm', '确认卡片', '识别结果的可编辑卡片：基本信息、动作与组、身体感受'],
    ['alert', '就医提醒', '出现警示症状时，确认卡片顶部的实底红提醒（吸顶）'],
    ['coach', '私教对话', '流式回复；带伤病提醒和免责声明'],
    ['coach-welcome', '新对话', '还没说话时的欢迎卡和建议问题'],
    ['coach-history', '历史会话', '会话列表：切换、新建、删除'],
    ['history', '训练记录', '近 12 周热力图 + 按月分组的记录'],
    ['detail', '训练详情', '概要、动作与组、身体反馈'],
    ['equipment', '识别器械', '拍照 / 选图'],
    ['equipment-result', '识别结果', '把握度、针对你的提醒、使用资料'],
    ['profile', '我的档案', '基础信息、伤病、身体指标、外观（风格切换）'],
  ]

  var state = {
    theme: 'dawn',
    screen: 'home',
    view: 'one',
  }

  var $theme = document.getElementById('theme-switch')
  var $view = document.getElementById('view-switch')
  var $nav = document.getElementById('screen-nav')
  var $main = document.getElementById('main')

  function readUrl() {
    var p = new URLSearchParams(location.search)
    var theme = p.get('theme')
    var screen = p.get('screen')
    var view = p.get('view')
    if (THEMES.some(function (t) { return t.id === theme })) state.theme = theme
    if (SCREEN_LIST.some(function (s) { return s[0] === screen })) state.screen = screen
    if (view === 'all' || view === 'one') state.view = view
  }

  function writeUrl() {
    var p = new URLSearchParams({ theme: state.theme, screen: state.screen, view: state.view })
    history.replaceState(null, '', location.pathname + '?' + p.toString())
  }

  function buildThemeSwitch() {
    $theme.innerHTML = THEMES.map(function (t) {
      return (
        '<button data-theme="' + t.id + '"' + (t.id === state.theme ? ' class="is-active"' : '') + '>' +
        '<span class="sw sw-' + t.id + '"></span>' + t.name +
        '<small>' + t.tagline + '</small></button>'
      )
    }).join('')
  }

  function buildScreenNav() {
    $nav.innerHTML = SCREEN_LIST.map(function (s) {
      return '<button data-screen="' + s[0] + '"' + (s[0] === state.screen ? ' class="is-active"' : '') + '>' + s[1] + '</button>'
    }).join('')
  }

  function phone(theme, id) {
    return (
      '<figure class="phone-wrap"><div class="phone">' +
      '<iframe src="screen.html?theme=' + theme + '&screen=' + id + '" title="' + id + '" loading="lazy"></iframe>' +
      '</div></figure>'
    )
  }

  function render() {
    writeUrl()
    Array.prototype.forEach.call($theme.children, function (b) {
      b.classList.toggle('is-active', b.getAttribute('data-theme') === state.theme)
    })
    Array.prototype.forEach.call($view.children, function (b) {
      b.classList.toggle('is-active', b.getAttribute('data-view') === state.view)
    })
    Array.prototype.forEach.call($nav.children, function (b) {
      b.classList.toggle('is-active', b.getAttribute('data-screen') === state.screen)
      b.classList.toggle('is-hidden', state.view === 'all')
    })

    if (state.view === 'all') {
      $main.innerHTML =
        '<div class="all">' +
        SCREEN_LIST.map(function (s) {
          return phone(state.theme, s[0]).replace(
            '</div></figure>',
            '</div><figcaption>' + s[1] + '</figcaption></figure>',
          )
        }).join('') +
        '</div>'
      return
    }

    var t = THEMES.filter(function (x) { return x.id === state.theme })[0]
    var s = SCREEN_LIST.filter(function (x) { return x[0] === state.screen })[0]
    $main.innerHTML =
      '<div class="one">' +
      phone(state.theme, s[0]) +
      '<aside class="notes">' +
      '<h2>' + t.name + ' · ' + s[1] + '</h2>' +
      '<p class="notes-lead">' + t.lead + '</p>' +
      '<h3>这套风格的考虑</h3><ul>' + t.points.map(function (p) { return '<li>' + p + '</li>' }).join('') + '</ul>' +
      '<h3>色板</h3><div class="palette">' +
      t.palette.map(function (c) { return '<div><i style="background:' + c[1] + '"></i><span>' + c[0] + '</span></div>' }).join('') +
      '</div>' +
      '<p class="screen-note">' + s[2] + '</p>' +
      '</aside></div>'
  }

  $theme.addEventListener('click', function (e) {
    var b = e.target.closest('button[data-theme]')
    if (!b) return
    state.theme = b.getAttribute('data-theme')
    render()
  })
  $view.addEventListener('click', function (e) {
    var b = e.target.closest('button[data-view]')
    if (!b) return
    state.view = b.getAttribute('data-view')
    render()
  })
  $nav.addEventListener('click', function (e) {
    var b = e.target.closest('button[data-screen]')
    if (!b) return
    state.screen = b.getAttribute('data-screen')
    render()
  })

  // 用键盘 ← → 切页面，1 / 2 / 3 切风格
  document.addEventListener('keydown', function (e) {
    if (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA') return
    var idx = SCREEN_LIST.findIndex(function (s) { return s[0] === state.screen })
    var tidx = THEMES.findIndex(function (t) { return t.id === state.theme })
    if (e.key === 'ArrowRight') {
      state.screen = SCREEN_LIST[(idx + 1) % SCREEN_LIST.length][0]
      render()
    } else if (e.key === 'ArrowLeft') {
      state.screen = SCREEN_LIST[(idx - 1 + SCREEN_LIST.length) % SCREEN_LIST.length][0]
      render()
    } else if (e.key >= '1' && e.key <= '3') {
      state.theme = THEMES[Number(e.key) - 1].id
      render()
    }
  })

  readUrl()
  buildThemeSwitch()
  buildScreenNav()
  render()
})()
