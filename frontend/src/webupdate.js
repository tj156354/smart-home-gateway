// 网页包代际核对：拉 index.html（no-store）比对入口 chunk 文件名。
// 启动/回前台自刷新与设置页“检查更新”按钮共用，避免两处各写一份正则。
export const currentEntry = () =>
  document.querySelector('script[type="module"][src]')?.getAttribute('src') || null

export async function fetchLatestEntry() {
  const response = await fetch(new URL('index.html', document.baseURI).href, { cache: 'no-store' })
  if (!response.ok) return null
  return (await response.text()).match(/<script type="module"[^>]*src="([^"]+)"/)?.[1] || null
}
