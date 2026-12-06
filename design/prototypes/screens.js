/**
 * 原型里每个页面的静态内容（示例数据写死在这里，不接后端）。
 *
 * 只用于设计评审：样式表直接引用 apps/miniapp/src/styles 下那几份，和 App 共用同一套类名与令牌，
 * 所以原型里看到的效果就是落到 App 里的效果。元素用 div / span / i（App 里对应 view / text / view）。
 */

const ic = (name, size = '') => `<i class="ic ic-${name}${size ? ' ic-' + size : ''}"></i>`

const tags = (list, cls = '') =>
  `<div class="tags">${list.map((t) => `<span class="tag ${cls}">${t}</span>`).join('')}</div>`

const metaItem = (icon, text) => `<span class="meta-item">${ic(icon, 'sm')}${text}</span>`

function sessionItem({ day, week, name, parts, count, sets, minutes, rpe, today = false }) {
  return `<div class="session-item">
    <div class="date-block${today ? ' is-today' : ''}"><span class="date-day">${day}</span><span class="date-week">${week}</span></div>
    <div class="session-main">
      <div class="session-name">${name}</div>
      ${tags(parts)}
      <div class="session-meta">
        ${metaItem('layers', `${count} 动作`)}${metaItem('list', `${sets} 组`)}
        ${minutes ? metaItem('clock', `${minutes} 分钟`) : ''}
      </div>
    </div>
    ${ic('chevron-right', 'session-arrow')}
  </div>`
}

/** 量表：n 格，选到 on */
function scale(n, on, extra = '', labels = '') {
  const segs = Array.from({ length: n }, (_, i) => i + 1)
    .map((v) => `<span class="scale-seg${v <= on ? ' is-on' : ''}">${v}</span>`)
    .join('')
  const ends = labels ? `<div class="scale-ends"><span>${labels[0]}</span><span>${labels[1]}</span></div>` : ''
  return `<div class="scale ${extra}">${segs}</div>${ends}`
}

/** 确认卡片里可编辑的一组。type 为空字符串表示正式组（不带底色） */
function setRow(idx, type, typeTag, cells, note, flag) {
  const fields = cells
    .map(([unit, value]) => `<span class="set-field"><span class="set-unit">${unit}</span><input value="${value}"></span>`)
    .join('')
  const typeHtml = type
    ? `<span class="set-type"><span class="tag ${typeTag || 'tag-muted'}">${type}</span>${ic('chevron-down', 'sm')}</span>`
    : `<span class="set-type"><span class="set-type-plain">正式组${ic('chevron-down', 'sm')}</span></span>`
  const flagHtml = flag ? `<span class="tag tag-warn set-flag">${flag}</span>` : ''
  return `<div class="set-row"><div class="set-row-head"><span class="set-idx">${idx}</span>${typeHtml}${flagHtml}<span class="set-del">${ic('x', 'sm')}</span></div><span class="set-fields">${fields}</span>${
    note ? `<div class="set-note">备注：${note}</div>` : ''
  }</div>`
}

/** 详情里只读的一组 */
function setline(idx, type, val, rpe) {
  return `<div class="setline"><span class="setline-idx">${idx}</span>${
    type ? `<span class="setline-type"><span class="tag tag-muted">${type}</span></span>` : ''
  }<span class="setline-val">${val}</span><span class="setline-rpe">${rpe ? 'RPE ' + rpe : ''}</span></div>`
}

const kg = (w, reps) => (w ? `<b>${w}</b> kg` : '<b>自重</b>') + ` <i>×</i> <b>${reps}</b> 次`

const SESSIONS = [
  { day: '4', week: '周五', name: '练背', parts: ['背阔肌', '肱二头肌'], count: 5, sets: 20, minutes: 75, rpe: '7.5' },
  { day: '2', week: '周三', name: '练胸', parts: ['胸', '肱三头肌'], count: 5, sets: 18, minutes: 70, rpe: '7' },
  { day: '30', week: '周一', name: '练腿', parts: ['股四头肌', '臀'], count: 6, sets: 22, minutes: 80, rpe: '8' },
  { day: '28', week: '周六', name: '跑步 5 公里', parts: ['有氧'], count: 1, sets: 1, minutes: 30 },
  { day: '27', week: '周五', name: '肩 + 手臂', parts: ['三角肌', '肱二头肌'], count: 6, sets: 24, minutes: 65, rpe: '7' },
  { day: '25', week: '周三', name: '练背', parts: ['背阔肌', '中下斜方肌'], count: 5, sets: 19, minutes: 70, rpe: '7.5' },
]

/* 近 12 周的热力图：一列一周、周一到周日，数字是当天练了几次（当前周只到周六） */
const HEAT_WEEKS = [
  '1010001', '1010100', '0010100', '1010101', '0001000', '1010100',
  '1000101', '0010110', '1010000', '0110100', '1011000', '0010110', '1010100',
].slice(-12)

function heatmap() {
  const labels = ['一', '', '三', '', '五', '', '日']
    .map((d) => `<span>${d}</span>`)
    .join('')
  const cells = HEAT_WEEKS.join('')
    .split('')
    .map((v) => `<span class="heat-cell heat-${v}"></span>`)
    .join('')
  return `<div class="heatmap">
    <div class="heatmap-body">
      <div class="heatmap-weekdays">${labels}</div>
      <div class="heatmap-grid">${cells}</div>
    </div>
    <div class="heatmap-foot"><span>11 周前</span><span class="heatmap-legend">少<span class="heat-dot" style="background:var(--heat-0)"></span><span class="heat-dot heat-1"></span><span class="heat-dot heat-2"></span><span class="heat-dot heat-3"></span>多</span><span>本周</span></div>
  </div>`
}

const notice = (kind, icon, title, items) =>
  `<div class="notice notice-${kind}">${ic(icon, 'notice-icon')}<div class="notice-body"><div class="notice-title">${title}</div>${items
    .map((t) => `<span class="notice-item">${t}</span>`)
    .join('')}</div></div>`

const SCREENS = {
  /* ---------------- 登录 ---------------- */
  login: {
    title: '登录',
    html: () => `
<div class="page login-page">
  <div class="login-orb login-orb-1"></div>
  <div class="login-orb login-orb-2"></div>
  <div class="login-hero">
    <div class="brand-mark">${ic('dumbbell', 'xl')}</div>
    <h1 class="login-title">AI 私教</h1>
    <p class="login-sub">说一句话，记下每一次训练</p>
    <ul class="feature-list">
      <li class="feature"><span class="icon-tint tint-accent">${ic('edit')}</span>
        <span class="feature-text"><span class="feature-name">一句话记录</span><span class="feature-desc">动作、重量、组数，AI 帮你整理</span></span></li>
      <li class="feature"><span class="icon-tint tint-2">${ic('chat')}</span>
        <span class="feature-text"><span class="feature-name">随问随答</span><span class="feature-desc">结合你的档案和伤病给建议</span></span></li>
      <li class="feature"><span class="icon-tint tint-info">${ic('camera')}</span>
        <span class="feature-text"><span class="feature-name">拍图识器械</span><span class="feature-desc">怎么调、怎么练、注意什么</span></span></li>
    </ul>
  </div>
  <div class="login-actions">
    <div class="field login-field"><input class="input" placeholder="昵称（选填），H5 开发者登录用"></div>
    <button class="btn btn-primary btn-lg btn-block">${ic('wechat')}微信一键登录</button>
    <p class="login-legal">登录后将自动创建你的训练档案</p>
  </div>
</div>`,
  },

  /* ---------------- 首页 ---------------- */
  home: {
    title: 'AI 私教',
    tab: 'home',
    html: () => `
<div class="page">
  <header class="home-head">
    <div><div class="eyebrow">12月5日 周六</div><h1 class="home-title">早上好，阿浩</h1></div>
    <div class="avatar">浩</div>
  </header>

  <section class="card week-card">
    <div class="stat-grid">
      <div class="stat"><div class="stat-num">3</div><div class="stat-label">本周训练</div></div>
      <div class="stat"><div class="stat-num">225</div><div class="stat-label">分钟</div></div>
      <div class="stat"><div class="stat-num">60</div><div class="stat-label">组</div></div>
      <div class="stat stat-accent"><div class="stat-num">4</div><div class="stat-label">连续周</div></div>
    </div>
  </section>

  <section class="hero-card">
    <span class="icon-tint icon-tint-lg tint-solid">${ic('edit', 'lg')}</span>
    <span class="hero-text"><span class="hero-title">记一笔训练</span><span class="hero-sub">一句话，AI 帮你整理成记录</span></span>
    ${ic('arrow-right', 'hero-arrow')}
  </section>

  <div class="action-grid">
    <section class="card action-card">
      <span class="icon-tint tint-2">${ic('chat')}</span>
      <span class="action-name">问私教</span><span class="action-sub">训练疑问随时问</span>
    </section>
    <section class="card action-card">
      <span class="icon-tint tint-info">${ic('camera')}</span>
      <span class="action-name">识别器械</span><span class="action-sub">拍一张就知道怎么用</span>
    </section>
  </div>

  <div class="section-head">
    <h2 class="section-title">最近训练</h2>
    <span class="section-link">全部记录${ic('chevron-right', 'sm')}</span>
  </div>
  <section class="card list-card">${SESSIONS.slice(0, 3).map(sessionItem).join('')}</section>
</div>`,
  },

  /* ---------------- 记一笔 ---------------- */
  log: {
    title: '记一笔训练',
    back: true,
    html: () => `
<div class="page">
  <header class="page-head">
    <h1 class="page-title">这次练了什么？</h1>
    <p class="page-sub">用你自己的话说，AI 整理成标准记录</p>
  </header>

  <section class="card composer">
    <textarea class="composer-input" placeholder="动作、重量、组数、感受，怎么顺口怎么说。比如：昨天练胸，卧推 60kg 5x5，最后两组力竭"></textarea>
    <div class="composer-foot">
      <span class="composer-count">0 / 4000</span>
      <button class="btn btn-primary">${ic('sparkles', 'sm')}开始识别</button>
    </div>
  </section>
  <div class="inline-hint">${ic('calendar', 'sm')}今天是 12月5日 周六，「昨天」按这个日期推算</div>

  <div class="section-head"><h2 class="section-title">不知道怎么写？点一句试试</h2></div>
  <div class="example">
    <span class="tag example-tag">练胸</span><span class="example-text">昨天练胸，卧推 60kg 5x5，最后力竭</span>${ic('plus', 'example-add')}
  </div>
  <div class="example">
    <span class="tag tag-info example-tag">练背</span><span class="example-text">周二练背 70 分钟，引体向上 3 组每组 8 个，划船 50kg 4x10，RPE 7</span>${ic('plus', 'example-add')}
  </div>
  <div class="example">
    <span class="tag tag-warn example-tag">有氧</span><span class="example-text">今天跑了 5 公里，用时 30 分钟</span>${ic('plus', 'example-add')}
  </div>
  <div class="example">
    <span class="tag tag-muted example-tag">练腿</span><span class="example-text">前天练腿：深蹲 100kg 5x5，腿举 120kg 3x12，练完 RPE 8</span>${ic('plus', 'example-add')}
  </div>

  <div class="section-head"><h2 class="section-title">识别之后</h2></div>
  <ol class="card steps">
    <li class="step"><span class="step-num">1</span><span class="step-text"><span class="step-name">说一句话</span><span class="step-desc">不用管格式，日期、重量、组数 AI 都能认</span></span></li>
    <li class="step"><span class="step-num">2</span><span class="step-text"><span class="step-name">核对卡片</span><span class="step-desc">识别结果先给你看，哪里不对都可以改</span></span></li>
    <li class="step"><span class="step-num">3</span><span class="step-text"><span class="step-name">确认入库</span><span class="step-desc">核对无误后才保存到训练记录</span></span></li>
  </ol>
</div>`,
  },

  /* ---------------- 确认卡片 ---------------- */
  confirm: {
    title: '确认训练',
    back: true,
    html: () => `
<div class="page page-bar">
  ${notice('warn', 'info', '待你确认', ['「划船」没写重量，按自重记录了。'])}
  <section class="card">
    <div class="card-head"><h2 class="card-title">基本信息</h2></div>
    <div class="field">
      <label class="field-label">训练日期</label>
      <div class="picker-value">${ic('calendar', 'sm')}<span>12月4日 周五</span>${ic('chevron-down', 'sm cell-arrow')}</div>
      <div class="field-hint">你说的是「昨天」</div>
    </div>
    <div class="field-row">
      <div class="field"><label class="field-label">训练名称</label><input class="input" value="练背"></div>
      <div class="field"><label class="field-label">时长 · 分钟</label><input class="input input-num" value="75"></div>
    </div>
    <div class="field">
      <label class="field-label">整体 RPE</label>
      ${scale(10, 7, 'scale-rpe scale-sm', ['很轻松', '力竭'])}
    </div>
    <div class="field-row">
      <div class="field"><label class="field-label">地点</label><input class="input" value="商业健身房"></div>
      <div class="field"><label class="field-label">练到的部位</label><div class="tags" style="padding:9px 0 6px">${tags(['背阔肌', '肱二头肌'])}</div></div>
    </div>
  </section>

  <div class="section-head"><h2 class="section-title">动作<span class="count-pill">3</span></h2></div>

  <section class="card exercise">
    <div class="exercise-head">
      <span class="exercise-index">1</span>
      <input class="exercise-name-input" value="引体向上">
      <span class="badge badge-ok">完全匹配</span><span class="exercise-delete">删除</span>
    </div>
    <div class="exercise-match">标准动作：引体向上<span class="match-score num">98%</span></div>
    ${tags(['背阔肌', '肱二头肌', '中下斜方肌'], 'tag-muted exercise-tags')}
    <div class="caution">${ic('shield', 'sm')}右肩有肩峰撞击史：别做颈后引体，出现夹痛立刻停</div>
    <div class="set-list">
      ${setRow(1, '', '', [['kg', ''], ['次', '8'], ['RPE', '7']], '最后一组借力')}
      ${setRow(2, '负重', 'tag-info', [['kg', '10'], ['次', '6'], ['RPE', '8']], '', '磅已换算')}
      ${setRow(3, '力竭组', 'tag-warn', [['kg', ''], ['次', '5'], ['RPE', '9']])}
    </div>
    <div class="exercise-foot"><button class="btn btn-ghost btn-sm">${ic('plus', 'sm')}加一组</button></div>
  </section>

  <section class="card exercise is-pending">
    <div class="exercise-head">
      <span class="exercise-index">2</span>
      <input class="exercise-name-input" value="划船">
      <span class="badge badge-warn">待确认</span><span class="exercise-delete">删除</span>
    </div>
    <div class="candidates">
      <div class="candidates-label">${ic('alert', 'sm')}识别不确定，选一个标准名称</div>
      <div class="chips">
        <span class="chip is-active">坐姿划船</span><span class="chip">单臂哑铃划船</span><span class="chip">杠铃划船</span><span class="chip chip-outline">都不是，按原话记录</span>
      </div>
    </div>
    <div class="set-list">
      ${setRow(1, '', '', [['kg', '50'], ['次', '10'], ['RPE', '7']])}
      ${setRow(2, '', '', [['kg', '50'], ['次', '10'], ['RPE', '7']])}
    </div>
    <div class="exercise-foot"><button class="btn btn-ghost btn-sm">${ic('plus', 'sm')}加一组</button><input class="input input-sub" placeholder="动作备注（选填），如：与卧推超级组"></div>
  </section>

  <section class="card exercise">
    <div class="exercise-head">
      <span class="exercise-index">3</span>
      <input class="exercise-name-input" value="跑步">
      <span class="badge">有氧距离</span><span class="exercise-delete">删除</span>
    </div>
    <div class="set-list">
      ${setRow(1, '有氧距离', 'tag-info', [['米', '2000'], ['秒', '620'], ['RPE', '6']])}
    </div>
  </section>

  <button class="btn btn-dashed btn-block" style="margin-bottom:16px">${ic('plus', 'sm')}手动加动作</button>

  <section class="card">
    <div class="card-head"><h2 class="card-title">身体感受<span class="card-sub">选填</span></h2></div>
    <div class="field">
      <label class="field-label">精力</label>
      ${scale(5, 4, '', ['疲惫', '充沛'])}
    </div>
    <div class="field-row">
      <div class="field"><label class="field-label">睡眠 · 小时</label><input class="input input-num" value="7.5"></div>
      <div class="field"><label class="field-label">睡眠质量</label>${scale(5, 3, 'scale-sm')}</div>
    </div>
    <div class="field">
      <label class="field-label">酸痛部位</label>
      <div class="soreness"><input class="input soreness-area" value="右肩">${scale(5, 2, 'scale-sm')}<span class="set-del">${ic('x', 'sm')}</span></div>
      <input class="input input-sub" value="练完第二天开始酸，按压时明显">
    </div>
  </section>

  <div class="bottom-bar">
    <div class="bottom-bar-summary"><span class="summary-num num">3</span> 个动作 · <span class="summary-num num">6</span> 组 · <span class="summary-num num">75</span> 分钟</div>
    <button class="btn btn-primary">确认入库</button>
  </div>
</div>`,
  },

  /* ---------------- 就医提醒（确认卡片顶部，单独看一眼） ---------------- */
  alert: {
    title: '确认训练',
    back: true,
    html: () => `
<div class="page page-bar">
  ${notice('alert', 'alert', '需要重视 · 就医提醒', ['你提到练中胸口发闷。如果再次出现，请立即停止训练并及时就医。'])}
  <section class="card">
    <div class="card-head"><h2 class="card-title">基本信息</h2></div>
    <div class="field"><label class="field-label">训练名称</label><input class="input" value="练胸"></div>
    <div class="field"><label class="field-label">备注</label><input class="input" value="最后一组的时候胸口有点闷，休息后缓解"></div>
  </section>
</div>`,
  },

  /* ---------------- 私教对话 ---------------- */
  coach: {
    title: '练胸日动作顺序怎么安排',
    back: true,
    html: () => `
<div class="chat-page">
  <div class="chat-toolbar">
    <div class="chat-toolbar-main"><div class="chat-sub">AI 私教 · 结合你的档案回答</div></div>
    <span class="icon-btn">${ic('history')}</span><span class="icon-btn">${ic('plus')}</span>
  </div>
  <div class="chat-scroll">
    <div class="chat-day">今天</div>

    <div class="msg msg-user"><div class="bubble">练胸日动作顺序怎么安排比较好？</div></div>

    <div class="msg msg-assistant">
      <div class="msg-avatar">${ic('dumbbell', 'sm')}</div>
      <div class="msg-body">
        <div class="bubble"><p>一般按<strong>大重量、多关节</strong>的动作打头，单关节的放后面：</p>
          <ol><li><strong>杠铃卧推</strong> 4 组 × 6–8 次</li><li><strong>上斜哑铃卧推</strong> 3 组 × 8–10 次</li><li><strong>双杠臂屈伸</strong> 3 组 × 10 次</li><li><strong>绳索下压</strong> 3 组 × 12–15 次</li></ol>
          <p>你有<strong>右肩肩峰撞击史</strong>，卧推下放时别让肘部低于肩平面。</p></div>
        <div class="msg-note">${ic('shield', 'sm')}<span class="msg-note-text">涉及伤病的话题只给一般性建议，不能替代医生。</span></div>
      </div>
    </div>

    <div class="msg msg-user"><div class="bubble">那热身怎么做？</div></div>

    <div class="msg msg-assistant">
      <div class="msg-avatar">${ic('dumbbell', 'sm')}</div>
      <div class="msg-body"><div class="bubble"><span class="typing"><i></i><i></i><i></i></span></div></div>
    </div>
  </div>
  <div class="chat-bar">
    <div class="chat-input-wrap"><textarea class="chat-input" rows="1" placeholder="问训练安排、动作要领、伤病注意…"></textarea></div>
    <button class="btn send-btn">${ic('arrow-up')}</button>
  </div>
</div>`,
  },

  /* ---------------- 新对话 ---------------- */
  'coach-welcome': {
    title: '新对话',
    back: true,
    html: () => `
<div class="chat-page">
  <div class="chat-toolbar">
    <div class="chat-toolbar-main"><div class="chat-sub">AI 私教 · 结合你的档案回答</div></div>
    <span class="icon-btn">${ic('history')}</span><span class="icon-btn">${ic('plus')}</span>
  </div>
  <div class="chat-scroll">
    <div class="card chat-welcome">
      <div class="msg-avatar chat-welcome-avatar">${ic('dumbbell')}</div>
      <div class="chat-welcome-title">我是你的 AI 私教</div>
      <div class="chat-welcome-text">训练怎么安排、动作怎么做、练完哪里不舒服，都可以问我。我会结合你的档案来回答。</div>
      <div class="chat-welcome-sub">不知道问什么？点一句试试</div>
      <div class="example" style="text-align:left">练胸日动作顺序怎么安排比较好？${ic('chevron-right', 'example-add')}</div>
      <div class="example" style="text-align:left">卧推的时候肩膀有点疼，是怎么回事？</div>
      <div class="example" style="text-align:left">深蹲时膝盖总是内扣，怎么纠正？</div>
      <div class="example" style="text-align:left;margin-bottom:0">这周只能练 3 次，帮我排一下</div>
    </div>
  </div>
  <div class="chat-bar">
    <div class="chat-input-wrap"><textarea class="chat-input" rows="1" placeholder="问训练安排、动作要领、伤病注意…"></textarea></div>
    <button class="btn send-btn is-off">${ic('arrow-up')}</button>
  </div>
</div>`,
  },

  /* ---------------- 历史会话 ---------------- */
  'coach-history': {
    title: '历史会话',
    back: true,
    html: () => `
<div class="page">
  <header class="page-head row-between">
    <div class="page-sub" style="margin-top:0">最近的在前 · 共 3 个会话</div>
    <button class="btn btn-soft btn-sm">${ic('plus', 'sm')}新对话</button>
  </header>
  <section class="card list-card">
    <div class="conv-item">
      <span class="icon-tint tint-2">${ic('chat')}</span>
      <div class="conv-main"><div class="conv-title">练胸日动作顺序怎么安排</div><div class="conv-sub">6 条消息 · 今天 14:05</div></div>
      <span class="conv-delete">${ic('trash', 'sm')}</span>
    </div>
    <div class="conv-item">
      <span class="icon-tint tint-2">${ic('chat')}</span>
      <div class="conv-main"><div class="conv-title">卧推的时候肩膀有点疼</div><div class="conv-sub">4 条消息 · 昨天 21:12</div></div>
      <span class="conv-delete">${ic('trash', 'sm')}</span>
    </div>
    <div class="conv-item">
      <span class="icon-tint tint-2">${ic('chat')}</span>
      <div class="conv-main"><div class="conv-title">这周只能练 3 次，帮我排一下</div><div class="conv-sub">8 条消息 · 11月28日</div></div>
      <span class="conv-delete">${ic('trash', 'sm')}</span>
    </div>
  </section>
</div>`,
  },

  /* ---------------- 训练记录 ---------------- */
  history: {
    title: '训练记录',
    tab: 'history',
    html: () => `
<div class="page">
  <header class="page-head row-between">
    <div><div class="eyebrow">近 12 周</div><div class="page-title">14 次训练，坚持得不错</div></div>
    <button class="btn btn-soft btn-sm">${ic('plus', 'sm')}记一笔</button>
  </header>
  <section class="card">
    <div class="stat-grid">
      <div class="stat"><div class="stat-num">14</div><div class="stat-label">训练次数</div></div>
      <div class="stat"><div class="stat-num">862</div><div class="stat-label">总分钟</div></div>
      <div class="stat stat-accent"><div class="stat-num">4</div><div class="stat-label">连续周</div></div>
    </div>
    ${heatmap()}
  </section>

  <div class="month-head"><span class="month-title">12月</span><span class="month-count">2 次 · 145 分钟</span></div>
  <section class="card list-card">${SESSIONS.slice(0, 2).map(sessionItem).join('')}</section>

  <div class="month-head"><span class="month-title">11月</span><span class="month-count">4 次 · 245 分钟</span></div>
  <section class="card list-card">${SESSIONS.slice(2).map(sessionItem).join('')}</section>
</div>`,
  },

  /* ---------------- 训练详情 ---------------- */
  detail: {
    title: '练背',
    back: true,
    html: () => `
<div class="page">
  <header class="detail-hero">
    <div class="eyebrow">12月4日 周五 · 商业健身房</div>
    <h1 class="detail-title">练背</h1>
    ${tags(['背阔肌', '肱二头肌', '中下斜方肌'])}
  </header>
  <section class="card">
    <div class="stat-grid">
      <div class="stat"><div class="stat-num">75</div><div class="stat-label">分钟</div></div>
      <div class="stat"><div class="stat-num">7.5</div><div class="stat-label">整体 RPE</div></div>
      <div class="stat"><div class="stat-num">5</div><div class="stat-label">动作</div></div>
      <div class="stat"><div class="stat-num">20</div><div class="stat-label">组</div></div>
    </div>
  </section>

  <div class="section-head"><h2 class="section-title">动作明细</h2></div>

  <section class="card exercise">
    <div class="exercise-head">
      <span class="exercise-index">1</span>
      <div class="exercise-name-wrap"><div class="exercise-name">引体向上</div></div>
    </div>
    ${tags(['背阔肌', '肱二头肌', '中下斜方肌'], 'tag-muted exercise-tags')}
    <div class="caution">${ic('shield', 'sm')}右肩有肩峰撞击史：别做颈后引体，出现夹痛立刻停</div>
    <div class="set-list">
      ${setline(1, '', kg('', 8), 7)}
      ${setline(2, '负重', kg(10, 6), 8)}
      ${setline(3, '力竭组', kg('', 5), 9)}
    </div>
  </section>

  <section class="card exercise">
    <div class="exercise-head">
      <span class="exercise-index">2</span>
      <div class="exercise-name-wrap"><div class="exercise-name">坐姿划船</div><div class="exercise-raw">原话：划船</div></div>
      <span class="badge badge-info">已确认</span>
    </div>
    ${tags(['背阔肌', '中下斜方肌', '肱二头肌'], 'tag-muted exercise-tags')}
    <div class="set-list">
      ${setline(1, '', kg(50, 10), 7)}${setline(2, '', kg(50, 10), 7)}${setline(3, '', kg(55, 8), 8)}${setline(4, '', kg(55, 8), 8)}
    </div>
  </section>

  <section class="card exercise">
    <div class="exercise-head">
      <span class="exercise-index">3</span>
      <div class="exercise-name-wrap"><div class="exercise-name">杠铃硬拉</div><div class="exercise-raw">原话：硬拉</div></div>
    </div>
    <div class="set-list">
      ${setline(1, '热身组', kg(60, 8), 4)}${setline(2, '', kg(100, 5), 7)}${setline(3, '', kg(100, 5), 8)}
    </div>
  </section>

  <section class="card">
    <div class="card-head"><h2 class="card-title">身体反馈</h2></div>
    <div class="feedback-row">
      <span class="feedback-label">${ic('zap', 'sm')}精力</span>
      <span class="feedback-val"><span class="feedback-num">4</span><span class="feedback-unit">/ 5</span><span class="feedback-dots"><span class="feedback-dot is-on"></span><span class="feedback-dot is-on"></span><span class="feedback-dot is-on"></span><span class="feedback-dot is-on"></span><span class="feedback-dot"></span></span></span>
    </div>
    <div class="feedback-row">
      <span class="feedback-label">${ic('moon', 'sm')}睡眠</span>
      <span class="feedback-val"><span class="feedback-num">7.5</span><span class="feedback-unit">小时 · 质量 3/5</span></span>
    </div>
    <div class="feedback-row">
      <span class="feedback-label">${ic('heart', 'sm')}酸痛</span>
      <span class="feedback-val"><span class="soreness-item">右肩（2/5）：练完第二天开始酸，按压时明显</span></span>
    </div>
    <div class="feedback-row">
      <span class="feedback-label">备注</span>
      <span class="feedback-val">状态不错，引体最后一组借力了</span>
    </div>
  </section>

  <button class="btn btn-quiet-danger btn-block detail-delete">${ic('trash', 'sm')}删除这条记录</button>
</div>`,
  },

  /* ---------------- 识别器械：拍照 ---------------- */
  equipment: {
    title: '识别器械',
    back: true,
    html: () => `
<div class="page">
  <div class="capture-frame">
    <i class="corner corner-tl"></i><i class="corner corner-tr"></i><i class="corner corner-bl"></i><i class="corner corner-br"></i>
    <div class="capture-empty"><span class="icon-tint icon-tint-lg tint-solid">${ic('camera', 'lg')}</span><span>对准整台器械</span></div>
    <div class="scanline"></div>
  </div>
  <div class="capture-actions">
    <button class="btn btn-primary btn-lg">${ic('camera')}拍照</button>
    <button class="btn btn-outline btn-lg">${ic('image')}从相册选</button>
  </div>
  <div class="inline-hint">${ic('info', 'sm')}拍整台器械、光线充足、避开反光，认得更准</div>
  <div class="equip-form">
    <div class="field"><input class="input" placeholder="一句话提示（选填），如：坐姿划船的那个机器"></div>
    <button class="btn btn-primary btn-lg btn-block" disabled>${ic('sparkles', 'sm')}开始识别</button>
    <p class="page-note" style="margin-top:10px">选好照片后开始识别，上传前会压缩到长边 1600 像素以内</p>
  </div>
</div>`,
  },

  /* ---------------- 识别器械：结果 ---------------- */
  'equipment-result': {
    title: '识别结果',
    back: true,
    html: () => `
<div class="page">
  ${notice('danger', 'shield', '给你的提醒', [
    '右肩有肩峰撞击史：拉的时候别让肘部超过身体平面，出现夹痛立刻停。',
    '先把座椅高度调到把手与胸口齐平。',
  ])}
  <section class="card result-head">
    <div class="result-thumb">${ic('camera', 'lg')}</div>
    <div class="result-main">
      <div class="result-name">坐姿划船机</div>
      <div class="result-badges"><span class="badge badge-ok">${ic('check', 'sm')}知识库核对过</span><span class="badge">划船类</span></div>
      <div class="confidence"><div class="confidence-track"><span class="confidence-fill" style="width:92%"></span></div><span class="confidence-num">92%</span></div>
      ${tags(['背阔肌', '肱二头肌', '中下斜方肌'])}
    </div>
  </section>

  <section class="card">
    <div class="card-head"><h2 class="card-title">使用资料</h2></div>
    <div class="guide-sec">
      <div class="guide-title">${ic('check', 'sm')}准备</div>
      <div class="li li-dot"><span class="li-text">坐稳，双脚踩实踏板，膝盖微屈</span></div><div class="li li-dot"><span class="li-text">把手与胸口齐平，肩膀下沉</span></div>
    </div>
    <div class="guide-sec">
      <div class="guide-title">${ic('list', 'sm')}步骤</div>
      <ul class="num-list">
        <div class="li"><span class="li-num">1</span><span class="li-text">挺胸、核心收紧，身体略后倾 10° 左右</span></div>
        <div class="li"><span class="li-num">2</span><span class="li-text">用肘部往后顶，把手拉到腹部</span></div>
        <div class="li"><span class="li-num">3</span><span class="li-text">顶点停一秒，肩胛骨夹紧</span></div>
        <div class="li"><span class="li-num">4</span><span class="li-text">慢放还原，手臂不完全伸直</span></div>
      </ul>
    </div>
    <div class="guide-callout">${ic('wind')}<div><b>呼吸</b>向后拉时呼气，还原时吸气，不要憋气。</div></div>
    <div class="guide-sec">
      <div class="guide-title">${ic('alert', 'sm')}常见错误</div>
      <div class="err">
        <div class="err-line">${ic('x', 'mark-bad')}<span class="text-bad">耸肩、用脖子发力</span></div>
        <div class="err-line">${ic('check', 'mark-good')}<span>肩膀下沉，想象用肘部往后顶</span></div>
        <div class="err-risk">短期风险：颈部酸胀 · 长期风险：颈肩劳损</div>
      </div>
      <div class="err">
        <div class="err-line">${ic('x', 'mark-bad')}<span class="text-bad">身体大幅前后晃动借力</span></div>
        <div class="err-line">${ic('check', 'mark-good')}<span>减轻重量，躯干只做小幅后倾</span></div>
      </div>
    </div>
    <div class="guide-sec">
      <div class="guide-title">${ic('repeat', 'sm')}替代器械</div>
      <div class="alt"><span class="alt-name">高位下拉</span><span>同样是纵向拉，对肩更友好</span></div>
    </div>
    <div class="guide-sec">
      <div class="guide-title">${ic('trending', 'sm')}变式说明<span class="spacer"></span>${ic('chevron-down', 'sm')}</div>
    </div>
  </section>

  <div class="capture-actions">
    <button class="btn btn-primary">${ic('camera')}再拍一张</button>
    <button class="btn btn-outline">${ic('image')}从相册选</button>
  </div>
</div>`,
  },

  /* ---------------- 我的档案 ---------------- */
  profile: {
    title: '我的档案',
    tab: 'profile',
    html: () => `
<div class="page">
  <header class="card profile-head">
    <div class="avatar avatar-lg">浩</div>
    <div class="profile-main">
      <div class="profile-name">阿浩</div>
      ${tags(['增肌', '中级', '每周 4 次'], 'tag-muted')}
    </div>
  </header>

  <section class="card">
    <div class="card-head"><h2 class="card-title">基础信息</h2></div>
    <div class="cell"><span class="cell-label">昵称</span><input class="input-plain" value="阿浩"></div>
    <div class="field" style="margin-top:12px"><label class="field-label">性别</label>
      <div class="chips"><span class="chip is-active">男</span><span class="chip">女</span><span class="chip">其他</span></div>
    </div>
    <div class="cell"><span class="cell-label">出生日期</span><span class="cell-value">1995年6月12日${ic('chevron-right', 'sm cell-arrow')}</span></div>
    <div class="field" style="margin-top:12px"><label class="field-label">训练目标</label>
      <div class="chips"><span class="chip is-active">增肌</span><span class="chip">减脂</span><span class="chip">力量</span><span class="chip">体能</span><span class="chip">体态改善</span></div>
    </div>
    <div class="field"><label class="field-label">经验水平</label>
      <div class="chips"><span class="chip">新手</span><span class="chip">初级</span><span class="chip is-active">中级</span><span class="chip">高级</span></div>
    </div>
    <div class="field-row">
      <div class="field"><label class="field-label">每周训练 · 次</label><input class="input input-num" value="4"></div>
      <div class="field"><label class="field-label">单次时长 · 分钟</label><input class="input input-num" value="75"></div>
    </div>
    <div class="field"><label class="field-label">可用器械<span class="field-hint" style="margin:0 0 0 6px">每行一项</span></label>
      <textarea class="textarea" rows="3">商业健身房
杠铃、哑铃、固定器械</textarea></div>
    <div class="field"><label class="field-label">偏好<span class="field-hint" style="margin:0 0 0 6px">每行一项</span></label>
      <textarea class="textarea" rows="2">不想在练腿日做有氧</textarea></div>
    <button class="btn btn-soft btn-block section-save">保存基础信息</button>
  </section>

  <section class="card">
    <div class="card-head"><h2 class="card-title">伤病情况</h2><button class="btn btn-ghost btn-xs">${ic('plus', 'sm')}添加</button></div>
    <div class="injury">
      <div class="injury-head">${ic('shield', 'sm')}<input class="injury-area" value="右肩"><span class="badge badge-warn">当前存在</span><span class="set-del">${ic('x', 'sm')}</span></div>
      <div class="injury-desc">肩峰撞击，外展超过肩高会痛</div>
      <div class="injury-advice">医嘱：避免大幅外展</div>
    </div>
    <div class="injury">
      <div class="injury-head">${ic('shield', 'sm')}<input class="injury-area" value="左膝"><span class="badge">既往</span><span class="set-del">${ic('x', 'sm')}</span></div>
      <div class="injury-desc">半月板 II 度损伤（2023）</div>
    </div>
  </section>

  <section class="card">
    <div class="card-head"><h2 class="card-title">身体指标</h2><span class="card-sub">12月1日记录</span></div>
    <div class="metric-grid">
      <div class="metric"><label class="metric-label">身高 cm</label><input class="metric-input" value="175"></div>
      <div class="metric"><label class="metric-label">体重 kg</label><input class="metric-input" value="68.5"></div>
      <div class="metric"><label class="metric-label">体脂 %</label><input class="metric-input" value="16.2"></div>
    </div>
    <div class="cell"><span class="cell-label">测量日期</span><span class="cell-value">12月1日 周二${ic('chevron-right', 'sm cell-arrow')}</span></div>
    <button class="btn btn-outline btn-block section-save">记录这一次指标</button>
  </section>

  <section class="card">
    <div class="card-head"><h2 class="card-title">外观</h2><span class="card-sub">风格随时可以换</span></div>
    <div class="theme-opts">
      <span class="theme-opt is-active"><span class="theme-swatch sw-dawn"></span>晨光</span>
      <span class="theme-opt"><span class="theme-swatch sw-night"></span>夜训</span>
      <span class="theme-opt"><span class="theme-swatch sw-blueprint"></span>蓝图</span>
    </div>
  </section>

  <button class="btn btn-quiet-danger btn-block profile-logout">退出登录</button>
</div>`,
  },
}

/* 经典脚本而不是 ES 模块：这样直接双击 index.html（file://）也能看 */
window.AF_SCREENS = SCREENS
