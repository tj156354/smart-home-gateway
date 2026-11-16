import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { ActionSheet, Button, Dialog, DotLoading, Input, Popup, ProgressBar, Toast } from 'antd-mobile'
import { AddOutline, ArrowsAltOutline, AudioOutline, CameraOutline, CheckOutline, CloseOutline, ContentOutline, DownlandOutline, FileOutline, FolderOutline, GlobalOutline, HistogramOutline, LeftOutline, LoopOutline, MoreOutline, PictureOutline, RedoOutline, TextOutline, VideoOutline } from 'antd-mobile-icons'
import { api, apiBlob, fsContentUrl, fsEnrich, fsPreviewUrl, fsThumbUrl, fsUploadUrl, fsZipUrl, isPlainBrowser, json, openExternalDownload, uploadFile } from '../api'
import { diag } from '../diag'

function formatSize(size) {
  if (size >= 1024 * 1024 * 1024) return `${(size / 1024 / 1024 / 1024).toFixed(1)} GB`
  if (size >= 1024 * 1024) return `${(size / 1024 / 1024).toFixed(1)} MB`
  if (size >= 1024) return `${(size / 1024).toFixed(0)} KB`
  return `${size} B`
}

// 实况照片配对：同目录同主名的图片+视频（如 IMG_123.JPG + IMG_123.MOV）视为一组，
// 相机直拷/电脑导入的动态照片普遍遵循该命名约定；视频部分不再单独成卡，跟随图片展示。
function stemOf(name) {
  const dot = name.lastIndexOf('.')
  return (dot > 0 ? name.slice(0, dot) : name).toLowerCase()
}
function pairLivePhotos(list) {
  const videos = new Map()
  list.filter(item => !item.dir && item.kind === 'video')
    .forEach(item => { if (!videos.has(stemOf(item.name))) videos.set(stemOf(item.name), item) })
  const pairs = {}
  const hidden = new Set()
  list.filter(item => !item.dir && item.kind === 'image').forEach(item => {
    const video = videos.get(stemOf(item.name))
    if (video) {
      pairs[item.path] = video
      hidden.add(video.path)
    }
  })
  return { pairs, hidden }
}

function iconOf(entry) {
  if (entry.kind === 'video') return <VideoOutline className="file-icon" />
  return <FileOutline className="file-icon" />
}

// 视频缩略图：滚入可视区才取 ticket，用 <video #t=0.5> 让浏览器/WebView 抽第一帧当封面，
// 服务端无需 ffmpeg；未加载或抽帧失败时回退灰色视频图标。
function VideoThumb({ path }) {
  const ref = useRef(null)
  const [src, setSrc] = useState(null)
  const [failed, setFailed] = useState(false)
  useEffect(() => {
    const node = ref.current
    if (!node) return
    let alive = true
    const io = new IntersectionObserver(entries => {
      if (!entries.some(e => e.isIntersecting)) return
      io.disconnect()
      fsContentUrl(path, 'inline')
        .then(url => { if (alive) setSrc(`${url}#t=0.5`) })
        .catch(() => { if (alive) setFailed(true) })
    }, { rootMargin: '200px' })
    io.observe(node)
    return () => { alive = false; io.disconnect() }
  }, [path])
  return <span ref={ref} className="video-thumb">
    {src && !failed
      ? <video src={src} muted playsInline preload="metadata" onError={() => setFailed(true)} />
      : <VideoOutline className="file-icon" />}
  </span>
}

// 文件卡片：APP 端不提供任何删除入口，删除只能在电脑直连硬盘操作
function FileCard({ entry, thumb, live, selecting, selected, onOpen, onDownload, onToggleSelect, onLongPress }) {
  // 长按进入多选（手机相册同款交互）：550ms 触发，位移过大/提前松开则取消
  const pressRef = useRef(null)
  const firedRef = useRef(false)
  function cancelPress() {
    if (pressRef.current) clearTimeout(pressRef.current)
    pressRef.current = null
  }
  function startPress(event) {
    if (entry.dir || selecting) return
    cancelPress()
    firedRef.current = false
    const t = event.touches?.[0] || event
    const start = { x: t.clientX, y: t.clientY }
    pressRef.current = setTimeout(() => {
      pressRef.current = null
      firedRef.current = true // 标记已触发，松手后的 click 不再打开预览
      navigator.vibrate?.(20)
      onLongPress(entry)
    }, 550)
    const onMove = ev => {
      const p = ev.touches?.[0] || ev
      if (Math.abs(p.clientX - start.x) > 10 || Math.abs(p.clientY - start.y) > 10) {
        cancelPress()
        window.removeEventListener('touchmove', onMove)
        window.removeEventListener('mousemove', onMove)
      }
    }
    window.addEventListener(event.touches ? 'touchmove' : 'mousemove', onMove)
  }
  function handleClick() {
    if (firedRef.current) { firedRef.current = false; return } // 长按已触发选中，忽略后续 click
    if (selecting) { if (!entry.dir) onToggleSelect(entry); return }
    onOpen(entry)
  }
  return <div className={`file-card${selected ? ' selected' : ''}`}>
    <div className="file-thumb" onClick={handleClick}
      onTouchStart={startPress} onTouchEnd={cancelPress} onTouchCancel={cancelPress}
      onMouseDown={startPress} onMouseUp={cancelPress} onMouseLeave={cancelPress}>
      {entry.dir
        ? <FolderOutline className="folder-icon" />
        : entry.kind === 'image' && thumb
          ? <img src={thumb} alt={entry.name} />
          : entry.kind === 'video'
            ? <VideoThumb path={entry.path} />
            : iconOf(entry)}
      {live && <span className="live-badge">LIVE</span>}
      {selecting && !entry.dir && <span className={`select-check${selected ? ' on' : ''}`}>{selected && <CheckOutline />}</span>}
    </div>
    <span className="file-name" title={entry.name}>{entry.name}</span>
    <span className="file-meta">{entry.dir ? '文件夹' : formatSize(entry.size)}</span>
    {!entry.dir && !selecting && <div className="file-actions">
      <Button size="mini" fill="none" onClick={event => { event.stopPropagation(); onDownload(entry) }}><DownlandOutline /> 下载</Button>
    </div>}
  </div>
}

// 分类栏：iOS 相册「媒体类型」式胶囊入口，顺序固定，只渲染当前目录 count>0 的分类。
// 计数与过滤用后端 category 字段（tier1）+ enrich 补判（tier2）；旧后端无该字段时计数全 0，整栏自动隐藏。
const CATEGORY_DEFS = [
  { key: 'video', label: '视频', icon: VideoOutline },
  { key: 'live', label: '实况', icon: CameraOutline },
  { key: 'gif', label: '动图', icon: LoopOutline },
  { key: 'raw', label: 'RAW', icon: HistogramOutline },
  { key: 'panorama', label: '全景', icon: ArrowsAltOutline },
  { key: 'pano360', label: '360°', icon: GlobalOutline },
  { key: 'screenshot', label: '截图', icon: ContentOutline },
  { key: 'image', label: '图片', icon: PictureOutline },
  { key: 'audio', label: '音频', icon: AudioOutline },
  { key: 'doc', label: '文档', icon: TextOutline },
  { key: 'other', label: '其他', icon: MoreOutline },
]

function CategoryBar({ counts, active, onPick }) {
  const shown = CATEGORY_DEFS.filter(def => counts[def.key] > 0)
  if (!shown.length) return null
  return <div className="category-bar">
    {shown.map(def => {
      const Icon = def.icon
      return <button key={def.key} className={`category-chip${active === def.key ? ' active' : ''}`}
        onClick={() => onPick(active === def.key ? null : def.key)}>
        <Icon className="chip-icon" /><span>{def.label}</span><span className="count">{counts[def.key]}</span>
      </button>
    })}
  </div>
}

// 重名询问：覆盖/忽略 单次生效，全部覆盖/全部忽略 记忆为本批后续默认策略
function askConflict(name) {
  return new Promise(resolve => {
    const handler = Dialog.show({
      title: '文件重名',
      content: `「${name}」在目标目录已存在，要覆盖还是忽略？`,
      actions: [
        [{ key: 'overwrite', text: '覆盖' }, { key: 'skip', text: '忽略' }],
        [{ key: 'allOverwrite', text: '全部覆盖', bold: true }, { key: 'allSkip', text: '全部忽略' }],
      ],
      onAction: action => { handler.close(); resolve(action.key) },
    })
  })
}

export default function FilesPage() {
  const [cwd, setCwd] = useState('')
  const [status, setStatus] = useState(null)
  const [entries, setEntries] = useState([])
  const [loading, setLoading] = useState(false)
  const [thumbs, setThumbs] = useState({})
  const [progress, setProgress] = useState(null)
  const [preview, setPreview] = useState(null)
  const [videoRotate, setVideoRotate] = useState(0)
  const previewBodyRef = useRef(null)
  const previewVideoRef = useRef(null)
  const [creating, setCreating] = useState(false)
  const [folderName, setFolderName] = useState('')
  const mediaInputRef = useRef(null)
  const fileInputRef = useRef(null)
  const gifInputRef = useRef(null)
  const [pickerOpen, setPickerOpen] = useState(false)
  const thumbsRef = useRef({})
  // 分类过滤：category=null 显示全部；overrides 为 enrich 异步补判结果 {path: category}
  const [category, setCategory] = useState(null)
  const [overrides, setOverrides] = useState({})
  // 多选模式：长按文件或点「多选」进入，选中集为文件 path；实况配对视频随图片自动带上
  const [selecting, setSelecting] = useState(false)
  const [selected, setSelected] = useState(() => new Set())
  const [livePlaying, setLivePlaying] = useState(false)
  const liveTimerRef = useRef(null)
  const liveVideoRef = useRef(null)
  // cwd 的同步真源：系统手势连续快速返回时，多个 app-back 会在 React 重渲染、
  // 重新注册监听器之前接连触发；若 goUp 读闭包里的旧 cwd，会反复算出同一上级而卡住。
  // 故用 ref 记录最新层级，navigateTo/goUp 每次同步改写，杜绝陈旧闭包。
  const cwdRef = useRef('')

  const { livePairs, hiddenLiveVideos } = useMemo(() => {
    const paired = pairLivePhotos(entries)
    return { livePairs: paired.pairs, hiddenLiveVideos: paired.hidden }
  }, [entries])
  const visibleEntries = useMemo(
    () => entries.filter(entry => !hiddenLiveVideos.has(entry.path)),
    [entries, hiddenLiveVideos])

  // enrich 补判合并进 category，再按分类聚合计数；实况配对的隐藏视频不计数（与网格可见卡片一致）
  const categorized = useMemo(
    () => entries.map(entry => overrides[entry.path] ? { ...entry, category: overrides[entry.path] } : entry),
    [entries, overrides])
  const counts = useMemo(() => {
    const acc = {}
    categorized.forEach(entry => {
      if (!entry.dir && !entry.liveVideo && entry.category) acc[entry.category] = (acc[entry.category] || 0) + 1
    })
    return acc
  }, [categorized])
  // 喂给网格的列表：无过滤沿用 visibleEntries（配对视频隐藏逻辑保留）；
  // live 只显示静图（配对视频 live=false 不入列）；其余按 category 精确匹配（目录 category=null 自然排除）
  const gridEntries = useMemo(() => {
    if (!category) return visibleEntries
    if (category === 'live') return categorized.filter(entry => !entry.dir && entry.live)
    return categorized.filter(entry => !entry.dir && entry.category === category)
  }, [category, visibleEntries, categorized])

  const loadStatus = useCallback(async () => {
    try { setStatus(await api('/api/fs/status')) } catch (error) { Toast.show(error.message) }
  }, [])

  const loadList = useCallback(async path => {
    setLoading(true)
    try {
      const list = await api(`/api/fs/list?path=${encodeURIComponent(path)}`)
      setEntries(list)
      // 清理上一目录缩略图，释放内存
      Object.values(thumbsRef.current).forEach(URL.revokeObjectURL)
      thumbsRef.current = {}
      setThumbs({})
      list.filter(item => item.kind === 'image').forEach(item => {
        apiBlob(fsThumbUrl(item.path))
          .then(blob => {
            const url = URL.createObjectURL(blob)
            thumbsRef.current[item.path] = url
            setThumbs(prev => ({ ...prev, [item.path]: url }))
          })
          .catch(() => {})
      })
      // tier2 分类异步补判（360/全景）：不阻塞网格渲染；目录已切换则丢弃结果防串数据；
      // 失败静默（分类栏退化为 tier1 计数）
      fsEnrich(path)
        .then(view => {
          if (cwdRef.current !== path || !view?.overrides?.length) return
          setOverrides(prev => {
            const next = { ...prev }
            view.overrides.forEach(item => { next[item.path] = item.category })
            return next
          })
        })
        .catch(() => {})
    } catch (error) {
      Toast.show(error.message)
      setEntries([])
    } finally {
      setLoading(false)
    }
  }, [])

  useEffect(() => {
    loadStatus()
    loadList(cwd)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [cwd])

  // 目录层级为纯组件状态：history 统一由 App.jsx 的 guard 哨兵接管，
  // 系统侧滑/浏览器返回先落 guard 态再由返回链经 app-back 事件逐级回调，不再误退桌面
  function navigateTo(path) {
    cwdRef.current = path
    setCwd(path)
  }

  // 返回上级：从同步 ref 读最新层级并立即回写，返回是否真的上移了一级。
  // 连续快速滑动时每次都能基于最新层级递减，不再卡在同一个上级。
  function goUp() {
    const prev = cwdRef.current
    if (!prev) return false
    const parent = prev.includes('/') ? prev.slice(0, prev.lastIndexOf('/')) : ''
    cwdRef.current = parent
    setCwd(parent)
    diag(`goUp:${prev || '~'}->${parent || '~'}`)
    return true
  }

  // 触摸手势：右滑（水平位移>70 且垂直<60）= 上级/关预览，弥补 Web 平台没有原生侧滑返回。
  // 仅屏蔽带控制条播放器的控制栏区域（避免与进度条拖动冲突）；
  // 预览黑边区域与网格视频缩略图上的滑动仍正常触发返回。
  const touchRef = useRef(null)
  function onTouchStart(event) {
    const t = event.touches[0]
    let inside = !!event.target.closest('iframe, input')
    if (!inside) {
      const player = event.target.closest('video')
      if (player?.controls) {
        const rect = player.getBoundingClientRect()
        inside = t.clientY > rect.bottom - Math.min(120, rect.height * 0.3)
      }
    }
    touchRef.current = { x: t.clientX, y: t.clientY, inside }
  }
  function swipeRight(event) {
    const start = touchRef.current
    touchRef.current = null
    if (!start || start.inside) return false
    const t = event.changedTouches[0]
    return t.clientX - start.x > 70 && Math.abs(t.clientY - start.y) < 60
  }
  function onGridTouchEnd(event) {
    if (!swipeRight(event)) return
    diag('swipe:grid')
    // 已在主页（无上级）时交给全局返回链（页签栈→两段式退出），与系统侧滑一致
    if (!goUp()) window.dispatchEvent(new Event('app-request-back'))
  }
  function onPreviewTouchEnd(event) {
    if (swipeRight(event)) closePreview()
  }

  // APP 壳返回键优先级链：预览层 > 多选模式 > 文件夹层级（事件由 App.jsx 派发）
  useEffect(() => {
    const onAppBack = event => {
      try {
        if (preview) { diag('appback:preview'); closePreview(); event.preventDefault(); return }
        if (selecting) { diag('appback:select'); exitSelect(); event.preventDefault(); return }
        if (goUp()) { diag('appback:up'); event.preventDefault() } else diag('appback:pass')
      } catch (error) {
        diag(`appback:err:${error?.message}`)
      }
    }
    window.addEventListener('app-back', onAppBack)
    return () => window.removeEventListener('app-back', onAppBack)
  }, [preview, selecting, cwd])

  // 切目录时退出多选并重置分类过滤，避免选中集/补判结果跨目录残留
  useEffect(() => {
    setSelecting(false)
    setSelected(new Set())
    setCategory(null)
    setOverrides({})
  }, [cwd])

  // enrich 补判可能让当前分类清零（如全部图片实为全景），自动回到「全部」
  useEffect(() => {
    if (category && !counts[category]) setCategory(null)
  }, [category, counts])

  // 切换分类时退出多选，避免选中集混入被过滤掉的条目
  function pickCategory(key) {
    setCategory(key)
    exitSelect()
  }

  // 多选期间隐藏底部悬浮导航：窄屏下它会盖住 sticky 多选栏的批量下载按钮
  useEffect(() => {
    document.body.classList.toggle('files-selecting', selecting)
    return () => document.body.classList.remove('files-selecting')
  }, [selecting])

  async function createFolder() {
    try {
      await api('/api/fs/mkdir', json('POST', { path: cwd, name: folderName }))
      setFolderName('')
      setCreating(false)
      loadList(cwd)
    } catch (error) {
      Toast.show(error.message)
    }
  }

  async function onUpload(event) {
    const picked = Array.from(event.target.files || [])
    event.target.value = ''
    if (!picked.length) return
    // 重名检测基准：当前目录已有文件 + 本批已上传/已存在的名字
    const existing = new Set(entries.filter(e => !e.dir).map(e => e.name))
    let policy = null // 本批记忆的策略：'overwrite' | 'skip'，未记忆则每次重名都问
    for (const file of picked) {
      let mode = 'rename'
      if (existing.has(file.name)) {
        let choice = policy
        if (!choice) {
          choice = await askConflict(file.name)
          if (choice === 'allOverwrite') { policy = 'overwrite'; choice = 'overwrite' }
          else if (choice === 'allSkip') { policy = 'skip'; choice = 'skip' }
        }
        mode = choice
      }
      if (mode === 'skip') continue
      setProgress({ name: file.name, value: 0 })
      try {
        await uploadFile(fsUploadUrl(cwd, mode), file, value => setProgress({ name: file.name, value }))
        existing.add(file.name)
      } catch (error) {
        Toast.show(error.message)
      }
    }
    setProgress(null)
    loadList(cwd)
    loadStatus()
  }

  function closePreview() {
    if (liveTimerRef.current) { clearTimeout(liveTimerRef.current); liveTimerRef.current = null }
    setLivePlaying(false)
    if (preview?.blob) URL.revokeObjectURL(preview.url)
    setPreview(null)
    setVideoRotate(0)
  }

  // 视频旋转：90°/270° 时先互换元素宽高再旋转，使旋转后恰好贴合预览区，横竖屏自主选择
  useEffect(() => {
    function applyRotate() {
      const box = previewBodyRef.current
      const video = previewVideoRef.current
      if (!box || !video) return
      const cs = getComputedStyle(box)
      const w = box.clientWidth - parseFloat(cs.paddingLeft) - parseFloat(cs.paddingRight)
      const h = box.clientHeight - parseFloat(cs.paddingTop) - parseFloat(cs.paddingBottom)
      // 按原生宽高比算恰好贴合的画面尺寸，元素只占可见画面：黑边区域留给滑动手势
      const sideways = videoRotate % 180 !== 0
      const vw = video.videoWidth || 16
      const vh = video.videoHeight || 9
      const a = sideways ? vh / vw : vw / vh
      const boxW = sideways ? h : w
      const boxH = sideways ? w : h
      const ew = Math.min(boxW, a * boxH)
      video.style.width = `${ew}px`
      video.style.height = `${ew / a}px`
      video.style.transform = videoRotate ? `rotate(${videoRotate}deg)` : ''
    }
    applyRotate()
    previewVideoRef.current?.addEventListener('loadedmetadata', applyRotate)
    window.addEventListener('resize', applyRotate)
    return () => {
      previewVideoRef.current?.removeEventListener('loadedmetadata', applyRotate)
      window.removeEventListener('resize', applyRotate)
    }
  }, [videoRotate, preview])

  // 实况照片预览：按住静图叠播配对视频（iOS 相册同款交互），视频地址首次按住时才懒加载
  function startLivePlayback() {
    if (liveTimerRef.current) clearTimeout(liveTimerRef.current)
    liveTimerRef.current = setTimeout(async () => {
      liveTimerRef.current = null
      try {
        let url = preview?.liveUrl
        if (!url) {
          url = await fsContentUrl(preview.liveEntry.path, 'inline')
          setPreview(prev => (prev ? { ...prev, liveUrl: url } : prev))
        }
        const video = liveVideoRef.current
        if (video) {
          video.currentTime = 0
          await video.play()
          setLivePlaying(true)
        }
      } catch { /* 实况视频拉取失败时保持静图，不打断预览 */ }
    }, 250)
  }
  function stopLivePlayback() {
    if (liveTimerRef.current) { clearTimeout(liveTimerRef.current); liveTimerRef.current = null }
    liveVideoRef.current?.pause()
    setLivePlaying(false)
  }

  async function openEntry(entry) {
    if (entry.dir) { navigateTo(entry.path); return }
    try {
      if (entry.kind === 'image') {
        const blob = await apiBlob(fsPreviewUrl(entry.path))
        const liveEntry = livePairs[entry.path]
        setPreview({ entry, url: URL.createObjectURL(blob), kind: 'image', blob: true,
          liveEntry: liveEntry || null, liveUrl: null })
      } else if (entry.kind === 'video') {
        const url = await fsContentUrl(entry.path, 'inline')
        setVideoRotate(0)
        setPreview({ entry, url, kind: 'video', blob: false })
      } else if (entry.kind === 'pdf') {
        const url = await fsContentUrl(entry.path, 'inline')
        setPreview({ entry, url, kind: 'pdf', blob: false })
      } else {
        const go = await Dialog.confirm({ content: `「${entry.name}」暂不支持在线预览，是否下载？` })
        if (go) download(entry)
      }
    } catch (error) {
      Toast.show(error.message)
    }
  }

  async function download(entry) {
    // 照片/视频按媒体对待：逐个下载，完成后经系统媒体扫描自动进相册，不封 zip
    if (entry.kind === 'image' || entry.kind === 'video') {
      const liveEntry = livePairs[entry.path]
      await downloadMediaBatch(liveEntry ? [entry, liveEntry] : [entry])
      return
    }
    const confirmed = await Dialog.confirm({
      content: `下载「${entry.name}」（${formatSize(entry.size)}）？将调起系统浏览器下载，文件保存在手机“下载/Download”目录`
    })
    if (!confirmed) return
    try {
      const url = await fsContentUrl(entry.path, 'attachment')
      await openExternalDownload(url, { name: entry.name, size: entry.size })
      Toast.show('已开始下载，请在通知栏或浏览器下载列表查看进度')
    } catch (error) {
      Toast.show(error.message)
    }
  }

  // 媒体批量下载：壳内逐个调起 DownloadManager（完成后照片/视频经系统媒体扫描进相册）；
  // 纯浏览器多文件会被"多次自动下载"拦截（只生效第一个），改打包 zip 一次下载
  async function downloadMediaBatch(list) {
    const total = list.reduce((sum, entry) => sum + (entry.size || 0), 0)
    if (list.length > 1 && await isPlainBrowser()) {
      const confirmed = await Dialog.confirm({
        content: `下载 ${list.length} 个照片/视频（${formatSize(total)}）？浏览器环境将打包为一个 zip 一次下载`
      })
      if (!confirmed) return false
      await downloadZip(list, '媒体')
      return true
    }
    const confirmed = await Dialog.confirm({
      content: list.length === 1
        ? `下载「${list[0].name}」（${formatSize(list[0].size)}）？将调起系统浏览器下载，完成后自动存入手机相册`
        : `逐个下载 ${list.length} 个照片/视频（${formatSize(total)}）？将调起系统浏览器依次下载，完成后自动存入手机相册`
    })
    if (!confirmed) return false
    try {
      for (const entry of list) {
        const url = await fsContentUrl(entry.path, 'attachment')
        await openExternalDownload(url, { name: entry.name, size: entry.size })
        if (list.length > 1) await new Promise(resolve => setTimeout(resolve, 700))
      }
      Toast.show(list.length === 1 ? '已调起浏览器，下载完成后会自动存入相册'
        : `已调起浏览器逐个下载 ${list.length} 个照片/视频，完成后自动存入相册`)
      return true
    } catch (error) {
      Toast.show(error.message)
      return false
    }
  }

  // 批量打包下载：后端把选中文件流式封成 zip（不压缩，仅封装），一次调起浏览器下载一个包
  async function downloadZip(fileEntries, label) {
    try {
      const url = await fsZipUrl(fileEntries.map(entry => entry.path))
      // zip 不压缩，成品体积≈各文件之和，供 blob 分支判是否超内存上限
      const total = fileEntries.reduce((sum, entry) => sum + (entry.size || 0), 0)
      await openExternalDownload(url, { name: '批量下载.zip', size: total })
      Toast.show('已开始打包下载，请在通知栏或浏览器下载列表查看进度')
    } catch (error) {
      Toast.show(`${label || '打包'}下载失败：${error.message}`)
    }
  }

  function toggleSelect(entry) {
    setSelected(prev => {
      const next = new Set(prev)
      if (next.has(entry.path)) next.delete(entry.path)
      else next.add(entry.path)
      return next
    })
  }

  function enterSelect(entry) {
    setSelecting(true)
    setSelected(new Set([entry.path]))
  }

  function exitSelect() {
    setSelecting(false)
    setSelected(new Set())
  }

  async function downloadSelected() {
    const byPath = new Map(entries.map(entry => [entry.path, entry]))
    const chosen = [...selected].map(path => byPath.get(path)).filter(Boolean)
    if (!chosen.length) return
    if (chosen.length === 1) { await download(chosen[0]); exitSelect(); return }
    // 纯浏览器：连续多次程序化下载会被拦截（实测 UC 只弹第一个的保存框），多选一律合并为单个 zip
    if (await isPlainBrowser()) {
      const withLive = [...chosen]
      chosen.forEach(entry => {
        const live = livePairs[entry.path]
        if (live && !withLive.some(item => item.path === live.path)) withLive.push(live)
      })
      const total = withLive.reduce((sum, entry) => sum + (entry.size || 0), 0)
      const confirmed = await Dialog.confirm({
        content: `将 ${withLive.length} 个文件（${formatSize(total)}）打包为一个 zip 下载？（浏览器不支持连续下载多个文件）`
      })
      if (confirmed) await downloadZip(withLive, '批量')
      exitSelect()
      return
    }
    // 照片/视频走媒体逐个下载（含实况照片配对的动态部分），其余文件才打包 zip
    const mediaSet = new Set()
    const media = []
    const others = []
    chosen.forEach(entry => {
      if (entry.kind === 'image' || entry.kind === 'video') {
        if (!mediaSet.has(entry.path)) { mediaSet.add(entry.path); media.push(entry) }
        const live = livePairs[entry.path]
        if (live && !mediaSet.has(live.path)) { mediaSet.add(live.path); media.push(live) }
      } else others.push(entry)
    })
    if (media.length) await downloadMediaBatch(media)
    if (others.length) {
      const total = others.reduce((sum, entry) => sum + (entry.size || 0), 0)
      const confirmed = await Dialog.confirm({ content: `将 ${others.length} 个文件（${formatSize(total)}）打包为 zip 下载？` })
      if (confirmed) await downloadZip(others, '批量')
    }
    exitSelect()
  }

  const crumbs = cwd ? cwd.split('/') : []

  return <div className="files-page">
    {status && !status.available && <div className="offline-banner">{status.message}</div>}
    {status && status.available && <div className="files-status">
      <span>已连接 {status.driveCount || 0} 个存储设备 · 剩余 {formatSize(status.freeSpace)} / 共 {formatSize(status.totalSpace)}</span>
    </div>}

    <div className="section-head">
      <Button size="mini" fill="none" disabled={!cwd} onClick={goUp}><LeftOutline /> 上级</Button>
      {cwd && <Button size="mini" color="primary" fill="none" onClick={() => setCreating(true)}><AddOutline /> 新建</Button>}
      {cwd && <Button size="mini" color="primary" fill="none" onClick={() => setPickerOpen(true)}><AddOutline /> 上传</Button>}
      {cwd && !selecting && <Button size="mini" fill="none" disabled={!gridEntries.some(entry => !entry.dir)}
        onClick={() => setSelecting(true)}><CheckOutline /> 多选</Button>}
      {/* 微信式上传：先选类型再调起对应系统选择器，照片/视频走缩略图墙，文件走 SAF 列表 */}
      <input ref={mediaInputRef} type="file" multiple accept="image/*,video/*" hidden onChange={onUpload} />
      <input ref={gifInputRef} type="file" multiple accept="image/gif" hidden onChange={onUpload} />
      <input ref={fileInputRef} type="file" multiple hidden onChange={onUpload} />
    </div>

    <div className="crumbs">
      <button className={crumbs.length ? 'crumb' : 'crumb active'} onClick={() => navigateTo('')}>存储设备</button>
      {crumbs.map((name, index) => {
        const path = crumbs.slice(0, index + 1).join('/')
        const last = index === crumbs.length - 1
        return <React.Fragment key={path}>
          <span className="crumb-sep">/</span>
          <button className={last ? 'crumb active' : 'crumb'} onClick={() => navigateTo(path)}>{name}</button>
        </React.Fragment>
      })}
    </div>

    {cwd && <CategoryBar counts={counts} active={category} onPick={pickCategory} />}

    {creating && <div className="folder-create">
      <Input placeholder="文件夹名称" value={folderName} onChange={setFolderName} />
      <Button size="small" color="primary" onClick={createFolder}>创建</Button>
      <Button size="small" onClick={() => setCreating(false)}>取消</Button>
    </div>}

    {progress && <div className="upload-progress">
      <span>{progress.name}</span>
      <ProgressBar percent={Math.round(progress.value * 100)} />
    </div>}

    {loading && <div className="empty-tip"><DotLoading color="primary" /> 正在加载</div>}

    {!loading && <div className="file-grid" onTouchStart={onTouchStart} onTouchEnd={onGridTouchEnd}
      onTouchCancel={() => { touchRef.current = null }}>
      {gridEntries.map(entry => <FileCard key={entry.path} entry={entry} thumb={thumbs[entry.path]}
        live={!!livePairs[entry.path]} selecting={selecting} selected={selected.has(entry.path)}
        onOpen={openEntry} onDownload={download} onToggleSelect={toggleSelect} onLongPress={enterSelect} />)}
      {!entries.length && !progress && <div className="empty-tip">{cwd ? '此文件夹为空，点击“上传”添加照片或视频，或“新建”创建文件夹' : '暂无可浏览的存储设备，请确认硬盘已插入主机'}</div>}
    </div>}

    {selecting && <div className="select-bar">
      <span className="select-count">已选 {selected.size} 项{selected.size ? ` · ${formatSize(entries.filter(entry => selected.has(entry.path)).reduce((sum, entry) => sum + (entry.size || 0), 0))}` : ''}</span>
      <Button size="small" color="primary" disabled={!selected.size} onClick={downloadSelected}><DownlandOutline /> 下载</Button>
      <Button size="small" fill="none" onClick={exitSelect}>取消</Button>
    </div>}

    <Popup visible={!!preview} onMaskClick={closePreview} bodyClassName="preview-popup">
      <div onTouchStart={onTouchStart} onTouchEnd={onPreviewTouchEnd}
        onTouchCancel={() => { touchRef.current = null }}>
      <div className="preview-head">
        <span>{preview?.entry?.name}</span>
        {preview?.kind === 'video' && (
          <Button size="mini" fill="none" onClick={() => setVideoRotate(r => (r + 90) % 360)}>
            <RedoOutline style={{ transform: `rotate(${videoRotate}deg)`, transition: 'transform .25s' }} />
          </Button>
        )}
        <Button size="mini" fill="none" onClick={() => download(preview.entry)}>下载</Button>
        <Button size="mini" fill="none" onClick={closePreview}><CloseOutline /></Button>
      </div>
      <div className="preview-body" ref={previewBodyRef}>
        {preview?.kind === 'image' && <div className="live-preview"
          onTouchStart={preview.liveEntry ? startLivePlayback : undefined}
          onTouchEnd={preview.liveEntry ? stopLivePlayback : undefined}
          onTouchCancel={preview.liveEntry ? stopLivePlayback : undefined}
          onMouseDown={preview.liveEntry ? startLivePlayback : undefined}
          onMouseUp={preview.liveEntry ? stopLivePlayback : undefined}
          onMouseLeave={preview.liveEntry ? stopLivePlayback : undefined}>
          <img src={preview.url} alt={preview.entry.name} style={livePlaying ? { visibility: 'hidden' } : undefined} />
          {preview.liveEntry && <video ref={liveVideoRef} src={preview.liveUrl || undefined}
            className="live-video" muted loop playsInline preload="none"
            style={{ display: livePlaying ? 'block' : 'none' }} />}
          {preview.liveEntry && !livePlaying && <span className="live-hint">LIVE · 按住播放</span>}
        </div>}
        {preview?.kind === 'video' && (preview.videoError
          ? <div className="video-error">
            <p>该视频的编码可能不支持在线播放（如 H.265/HEVC）</p>
            <Button size="small" color="primary" onClick={() => download(preview.entry)}>下载后观看</Button>
          </div>
          : <video ref={previewVideoRef} src={preview.url} controls playsInline preload="metadata"
            onError={() => setPreview(prev => ({ ...prev, videoError: true }))} />)}
        {preview?.kind === 'pdf' && <iframe src={preview.url} title={preview.entry.name} />}
      </div>
      </div>
    </Popup>

    <ActionSheet visible={pickerOpen} cancelText="取消"
      actions={[{ text: '照片/视频', key: 'media' }, { text: '动图', key: 'gif' }, { text: '文件', key: 'file' }]}
      onClose={() => setPickerOpen(false)}
      onAction={action => {
        setPickerOpen(false)
        if (action.key === 'media') mediaInputRef.current?.click()
        else if (action.key === 'gif') gifInputRef.current?.click()
        else fileInputRef.current?.click()
      }} />
  </div>
}
