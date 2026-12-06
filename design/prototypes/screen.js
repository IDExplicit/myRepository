/**
 * 单个页面的原型：screen.html?theme=dawn&screen=home
 * 按参数把某个风格下的某个页面渲染出来，并在顶上补上状态栏 / 导航栏、（tab 页）底部的 tabBar。
 * 画廊（gallery.js）用 iframe 加载这个页面，所以 375×812 的 iframe 就是一台「手机」。
 */
;(function () {
  var params = new URLSearchParams(location.search)
  var theme = params.get('theme') || 'dawn'
  var screenId = params.get('screen') || 'home'
  var SCREENS = window.AF_SCREENS
  var screen = SCREENS[screenId] || SCREENS.home
  var root = document.getElementById('root')

  // iPhone 的尺寸：状态栏 44 + 导航栏 44，底部 Home 指示条区域 34
  var NAV = 88
  var TAB = 50
  var SAFE = 34

  root.className = 'app theme-' + theme
  root.style.setProperty('--window-top', NAV + 'px')
  root.style.setProperty('--window-bottom', screen.tab ? TAB + SAFE + 'px' : '0px')
  root.style.setProperty('--safe-bottom', SAFE + 'px')

  var html = ''
  html +=
    '<div class="proto-status"><span>9:41</span><span class="proto-status-icons">' +
    '<span class="proto-signal"><i></i><i></i><i></i><i></i></span><i class="ic ic-wifi ic-sm"></i><span class="proto-battery"></span></span></div>'
  html += '<div class="proto-nav">' + (screen.back ? '<span class="proto-back"><i class="ic ic-chevron-left"></i></span>' : '')
  html += '<span class="proto-nav-title">' + screen.title + '</span>'
  html += '<span class="proto-capsule"><span class="proto-dots"><i></i><i></i><i></i></span><span class="proto-target"></span></span></div>'

  html += screen.html()

  if (screen.tab) {
    html +=
      '<div class="proto-tabbar">' +
      [
        ['home', '首页'],
        ['dumbbell', '训练'],
        ['user', '档案'],
      ]
        .map(function (t) {
          var active = screen.tab === t[1] || (screen.tab === 'history' && t[1] === '训练') || (screen.tab === 'profile' && t[1] === '档案')
          return '<span class="proto-tab' + (active ? ' is-active' : '') + '"><i class="ic ic-' + t[0] + '"></i>' + t[1] + '</span>'
        })
        .join('') +
      '</div><div class="proto-home-bar"></div>'
  } else {
    html += '<div class="proto-home-bar"></div>'
  }

  root.innerHTML = html
  document.title = screen.title + ' · ' + theme
})()
