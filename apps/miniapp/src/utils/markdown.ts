/**
 * 把模型回复里的 Markdown 转成 rich-text 组件能渲染的 HTML。
 *
 * 私教回复里实际会出现的是：段落、标题、无序 / 有序列表、加粗、行内代码，所以只处理这几种。
 * 小程序端的 rich-text 不认 class，样式全部写成行内 style（数值和 styles/pages.css 里 .bubble 的保持一致）；
 * 所有文字先转义再拼 HTML，不存在注入问题。
 */
export function markdownToHtml(src: string): string {
  const lines = (src || '').replace(/\r\n?/g, '\n').split('\n')
  const html: string[] = []
  let list: 'ul' | 'ol' | null = null
  const closeList = () => {
    if (list) {
      html.push(`</${list}>`)
      list = null
    }
  }

  for (const raw of lines) {
    const trimmed = raw.trim()
    if (!trimmed) {
      closeList()
      continue
    }

    const heading = /^#{1,6}\s+(.*)$/.exec(trimmed)
    if (heading) {
      closeList()
      html.push(`<h3 style="margin:0 0 8px;font-size:15px;font-weight:600;">${inline(heading[1])}</h3>`)
      continue
    }

    // 流式输出到一半时，单独一行「-」或「1.」后面还没有内容，按普通文字显示
    const bullet = /^[-*•]\s+(.+)$/.exec(trimmed)
    if (bullet) {
      if (list !== 'ul') {
        closeList()
        html.push('<ul style="margin:0 0 8px;padding-left:20px;">')
        list = 'ul'
      }
      html.push(`<li style="margin:0 0 4px;">${inline(bullet[1])}</li>`)
      continue
    }

    const ordered = /^\d+[.、)]\s+(.+)$/.exec(trimmed)
    if (ordered) {
      if (list !== 'ol') {
        closeList()
        html.push('<ol style="margin:0 0 8px;padding-left:22px;">')
        list = 'ol'
      }
      html.push(`<li style="margin:0 0 4px;">${inline(ordered[1])}</li>`)
      continue
    }

    closeList()
    html.push(`<p style="margin:0 0 8px;">${inline(trimmed)}</p>`)
  }
  closeList()
  return html.join('')
}

function inline(text: string): string {
  return escapeHtml(text)
    .replace(
      /`([^`]+)`/g,
      // 回退色取深浅底上都看得清的中性色：小程序的 rich-text 里不一定能继承到页面的令牌
      '<code style="padding:0 5px;border-radius:4px;font-size:13px;background:var(--surface-3, rgba(127,127,127,.28));">$1</code>',
    )
    .replace(/\*\*([^*\n]+)\*\*/g, '<strong>$1</strong>')
}

function escapeHtml(text: string): string {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}
