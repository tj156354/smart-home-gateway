import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { ActionSheet, Button, Dialog, DotLoading, Input, Popup, ProgressBar, Toast } from 'antd-mobile'
import { AddOutline, ArrowsAltOutline, AudioOutline, CameraOutline, CheckOutline, CloseOutline, ContentOutline, DeleteOutline, DownlandOutline, EditSOutline, FileOutline, FolderOutline, GlobalOutline, HistogramOutline, LeftOutline, LockOutline, LoopOutline, MoreOutline, PictureOutline, RedoOutline, RightOutline, TextOutline, UserOutline, VideoOutline } from 'antd-mobile-icons'
import { api, apiBlob, fsAlias, fsAlbumAssignPlace, fsAlbumDocLabel, fsAlbumDocTypes, fsAlbumDocuments, fsAlbumFaceReassign, fsAlbumPersonMerge, fsAlbumPersonRename, fsAlbumPersons, fsAlbumPhotosByDoc, fsAlbumPhotosByGroup, fsAlbumPhotosByPerson, fsAlbumPhotosByPlace, fsAlbumPhotosByScene, fsAlbumPlaces, fsAlbumScenes, fsAlbumSimilar, fsAlbumStatus, fsAlbumUnplaced, fsContentUrl, fsDelete, fsEnrich, fsMove, fsPreviewUrl, fsThumbUrl, fsTrash, fsTrashEmpty, fsTrashPurge, fsTrashRestore, fsUploadUrl, fsZipUrl, isPlainBrowser, json, openExternalDownload, uploadFile } from '../api'
import { diag } from '../diag'
import LoadFailed from '../components/LoadFailed'

function formatSize(size) {
  if (size >= 1024 * 1024 * 1024) return `${(size / 1024 / 1024 / 1024).toFixed(1)} GB`
  if (size >= 1024 * 1024) return `${(size / 1024 / 1024).toFixed(1)} MB`
  if (size >= 1024) return `${(size / 1024).toFixed(0)} KB`
  return `${size} B`
}

// 缩略图三档规格：捏合/按钮切换，列数随屏宽取不同值，档位记忆在本地
const TIERS = ['s', 'm', 'l']
const TIER_LABEL = { s: '小', m: '中', l: '大' }
const TIER_COLS = { narrow: { s: 6, m: 4, l: 3 }, wide: { s: 10, m: 7, l: 5 } }

function dayStart(ms) { const d = new Date(ms); d.setHours(0, 0, 0, 0); return d.getTime() }
function dayLabel(day) {
  const d = new Date(day)
  const diff = Math.round((dayStart(Date.now()) - day) / 86400000)
  return {
    base: `${d.getFullYear()}年${d.getMonth() + 1}月${d.getDate()}日`,
    tag: diff === 0 ? '今天' : diff === 1 ? '昨天' : null,
    week: `周${'日一二三四五六'[d.getDay()]}`,
  }
}
function fmtDateTime(ms) {
  const d = new Date(ms)
  const p = n => String(n).padStart(2, '0')
  return `${d.getFullYear()}年${d.getMonth() + 1}月${d.getDate()}日 ${p(d.getHours())}:${p(d.getMinutes())}`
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

// 显示别名优先（后端 Entry.alias），真实文件名仍用于配对/分类/下载
const displayName = entry => entry.alias || entry.name

// 长按手势（550ms 触发，位移过大/提前松开/第二指落下即取消）：相册瓷砖与文件夹卡片共用。
// consumeClick 吞掉长按触发后的那次 click，避免松手又打开预览/进入目录。
function useLongPress(onTrigger, disabled) {
  const pressRef = useRef(null)
  const firedRef = useRef(false)
  const multiRef = useRef(null)
  const moveRef = useRef(null)
  function cancelPress() {
    if (pressRef.current) clearTimeout(pressRef.current)
    pressRef.current = null
    if (multiRef.current) {
      window.removeEventListener('touchstart', multiRef.current)
      multiRef.current = null
    }
    if (moveRef.current) {
      window.removeEventListener('touchmove', moveRef.current)
      window.removeEventListener('mousemove', moveRef.current)
      moveRef.current = null
    }
  }
  function startPress(event) {
    if (disabled) return
    cancelPress()
    firedRef.current = false
    const t = event.touches?.[0] || event
    const start = { x: t.clientX, y: t.clientY }
    pressRef.current = setTimeout(() => {
      pressRef.current = null
      firedRef.current = true
      navigator.vibrate?.(20)
      onTrigger()
    }, 550)
    const onMove = ev => {
      const p = ev.touches?.[0] || ev
      if (Math.abs(p.clientX - start.x) > 10 || Math.abs(p.clientY - start.y) > 10) cancelPress()
    }
    moveRef.current = onMove
    window.addEventListener(event.touches ? 'touchmove' : 'mousemove', onMove)
    // 第二指落下=捏合调档手势，立即取消长按，避免静止双指误触发
    if (event.touches) {
      multiRef.current = ev => { if (ev.touches.length > 1) cancelPress() }
      window.addEventListener('touchstart', multiRef.current)
    }
  }
  return {
    handlers: {
      onTouchStart: startPress, onTouchEnd: cancelPress, onTouchCancel: cancelPress,
      onMouseDown: startPress, onMouseUp: cancelPress, onMouseLeave: cancelPress,
    },
    consumeClick() {
      if (firedRef.current) { firedRef.current = false; return true }
      return false
    },
  }
}

// 文件夹卡片（横条 chip / 网格 tile 两种形态）：点击进入，长按弹操作菜单
function FolderButton({ folder, variant, onOpen, onLongPress }) {
  const { handlers, consumeClick } = useLongPress(() => onLongPress(folder), false)
  const priv = folder.privateDir
  const cls = (variant === 'chip' ? 'folder-chip' : 'folder-tile') + (priv ? ' private' : '')
  const iconCls = variant === 'chip' ? 'folder-chip-icon' : 'folder-tile-icon'
  const Icon = priv ? LockOutline : FolderOutline
  const tag = priv ? <em className="folder-private-tag">私有</em> : null
  return <button className={cls} {...handlers} onClick={() => { if (!consumeClick()) onOpen(folder) }}>
    <Icon className={iconCls} />
    {variant === 'chip' ? <span>{displayName(folder)}{tag}</span>
      : <span className="folder-tile-name">{displayName(folder)}{tag}</span>}
  </button>
}

// 相册瓷砖：纯缩略图，不带文件名/大小/下载按钮（点开预览才显示详情与下载）。
// 长按弹出操作菜单（移动/改别名/删除/多选），多选模式下单击勾选。
function AlbumTile({ entry, thumb, live, selecting, selected, onOpen, onToggleSelect, onLongPress }) {
  const { handlers, consumeClick } = useLongPress(() => onLongPress(entry), selecting)
  function handleClick() {
    if (consumeClick()) return // 长按已触发菜单，忽略后续 click
    if (selecting) { onToggleSelect(entry); return }
    onOpen(entry)
  }
  return <div className={`album-tile${selected ? ' selected' : ''}`} onClick={handleClick} {...handlers}>
    {entry.kind === 'image' && thumb
      ? <img src={thumb} alt={entry.name} />
      : entry.kind === 'video'
        ? <VideoThumb path={entry.path} />
        : iconOf(entry)}
    {live && <span className="live-badge">LIVE</span>}
    {selecting && <span className={`select-check${selected ? ' on' : ''}`}>{selected && <CheckOutline />}</span>}
  </div>
}

// 智能相册缩略图懒加载：滚入可视区才取 blob，结果缓存进共享 Map（跨桶/封面复用），
// 避免一个地点桶聚合上千张照片时一次性拉满缩略图撑爆内存。cache 为 useRef(new Map())。
function useLazyThumb(rel, cache) {
  const ref = useRef(null)
  const [src, setSrc] = useState(() => (rel && cache.get(rel)) || null)
  useEffect(() => {
    if (!rel || src) return
    const node = ref.current
    if (!node) return
    let alive = true
    const io = new IntersectionObserver(entries => {
      if (!entries.some(e => e.isIntersecting)) return
      io.disconnect()
      apiBlob(fsThumbUrl(rel))
        .then(blob => {
          const url = URL.createObjectURL(blob)
          cache.set(rel, url)
          if (alive) setSrc(url)
        })
        .catch(() => {})
    }, { rootMargin: '300px' })
    io.observe(node)
    return () => { alive = false; io.disconnect() }
  }, [rel, src, cache])
  return [ref, src]
}

// 分类桶卡片：封面缩略图 + 名称 + 数量，点击进入该桶的照片墙
function BucketCard({ coverRel, label, count, cache, onOpen }) {
  const [ref, src] = useLazyThumb(coverRel, cache)
  return <button className="bucket-card" ref={ref} onClick={onOpen}>
    <span className="bucket-cover">{src ? <img src={src} alt="" /> : <PictureOutline className="file-icon" />}</span>
    <span className="bucket-label" title={label}>{label}</span>
    <span className="bucket-count">{count} 项</span>
  </button>
}

// 智能相册照片瓷砖：复用 AlbumTile 的长按/多选/预览交互，缩略图走懒加载
// 照片瓷砖 + 懒加载缩略图：目录网格与相册钻入共用，滚入可视区才取 blob，
// 避免几百张的目录在慢链路下一次性打满连接池
function LazyAlbumTile({ entry, cache, live, selecting, selected, onOpen, onToggleSelect, onLongPress }) {
  const [ref, src] = useLazyThumb(entry.path, cache)
  return <div className="album-lazy-tile" ref={ref}>
    <AlbumTile entry={entry} thumb={src} live={live} selecting={selecting} selected={selected}
      onOpen={onOpen} onToggleSelect={onToggleSelect} onLongPress={onLongPress} />
  </div>
}

// 分类栏：iOS 相册「媒体类型」式胶囊入口，顺序固定，只渲染当前目录 count>0 的分类。
// 计数与过滤用后端 category 字段（tier1）+ enrich 补判（tier2）；旧后端无该字段时计数全 0，整栏自动隐藏。
const CATEGORY_DEFS = [
  { key: 'video', label: '视频', icon: VideoOutline },
  { key: 'live', label: '动态照片', icon: CameraOutline },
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
      content: `「${name}」在目标目录已存在。覆盖会把旧文件移入回收站（可恢复），忽略则保留旧文件、跳过这张。`,
      actions: [
        [{ key: 'overwrite', text: '覆盖' }, { key: 'skip', text: '忽略' }],
        [{ key: 'allOverwrite', text: '全部覆盖' }, { key: 'allSkip', text: '全部忽略' }],
      ],
      onAction: action => { handler.close(); resolve(action.key) },
    })
  })
}

// 索引分阶段回填（向量→场景→人脸），空分类必须说清是「这一阶段还没轮到」还是「跑完了确实没有」
function albumEmptyTip(view, status) {
  const total = status?.photos || 0
  const done = view === 'person' ? status?.faceScanned : view === 'scene' ? status?.scened : null
  const stage = view === 'person' ? '人脸扫描' : '场景识别'
  if (done != null && total > 0) {
    if (done === 0) return `${stage}尚未开始（排在向量回填、场景识别之后）：当前向量 ${status.embedded}/${total}、场景 ${status.scened}/${total}。主机开机时自动续跑，扫到这里才会有内容。`
    if (done < total) return `${stage}已完成 ${done}/${total}，这部分里暂无可归类的照片；剩余照片主机开机时自动续跑。`
    return view === 'person' ? '已扫完全部照片，未发现人脸。' : '已识别完全部照片，未得到场景分类。'
  }
  return view === 'place' ? '暂无地点分类：照片需含 GPS 信息，且后台索引已建立'
    : view === 'scene' ? '暂无场景分类：后台索引建立后自动识别照片场景（海滩/山川/室内等）'
    : view === 'person' ? '暂无人物：后台索引建立后自动聚类照片中的人脸，可命名/合并/纠错'
    : view === 'doc' ? '暂无证件：进入任一分类多选照片「标注证件」，每类至少 3 张，夜间自动训练后归类'
    : '暂无相似分组：后台索引建立后自动聚合相似照片'
}

// 进度条文案：不在索引中也要显示，否则主机关机或补跑触发前，空分类页看起来像坏了
function AlbumProgressTip({ status }) {
  if (!status?.photos) return null
  const { photos, embedded, scened, faceScanned, indexing } = status
  if (!indexing && embedded >= photos && scened >= photos && faceScanned >= photos) return null
  return <div className="album-indexing-tip">
    {indexing ? '索引进行中' : '索引未完成，主机开机时自动续跑'}：向量 {embedded}/{photos} · 场景 {scened}/{photos} · 人脸 {faceScanned}/{photos}
  </div>
}

// 人工指定地点输入框：目录整批归置或已选照片批量打标共用
function PlacePicker({ request, onCancel, onConfirm }) {
  const [place, setPlace] = useState('')
  useEffect(() => { if (request) setPlace('') }, [request])
  const title = request?.dir != null
    ? `归置目录「${request.dir || '根目录'}」（${request.count} 张）`
    : `为已选 ${request?.count ?? 0} 张照片指定地点`
  return <Dialog visible={!!request} title={title}
    content={<div className="place-picker">
      <Input placeholder="地点名称，如：西安市" value={place} onChange={setPlace} clearable />
      <div className="place-picker-tip">人工地点夜间重索引不会覆盖</div>
    </div>}
    actions={[{ key: 'cancel', text: '取消' }, { key: 'ok', text: '确定', bold: true, disabled: !place.trim() }]}
    onAction={action => { if (action.key === 'ok') onConfirm(place.trim()); else onCancel() }}
    onClose={onCancel} />
}

// 人物命名：钻入页头部「命名」调起，给聚类出的人物起名字
function PersonRename({ request, onCancel, onConfirm }) {
  const [name, setName] = useState('')
  useEffect(() => { if (request) setName(request.name || '') }, [request])
  return <Dialog visible={!!request} title={`命名人物（${request?.count ?? 0} 张照片）`}
    content={<div className="place-picker">
      <Input placeholder="称呼，如：妈妈" value={name} onChange={setName} clearable />
      <div className="place-picker-tip">仅影响相册展示，可随时改名</div>
    </div>}
    actions={[{ key: 'cancel', text: '取消' }, { key: 'ok', text: '确定', bold: true, disabled: !name.trim() }]}
    onAction={action => { if (action.key === 'ok') onConfirm(name.trim()); else onCancel() }}
    onClose={onCancel} />
}

// 人物合并：把当前人物的全部人脸并入所选目标人物（聚类宁拆勿错并，靠合并纠正拆分）
function PersonMerge({ request, onCancel, onConfirm }) {
  const [target, setTarget] = useState(null)
  const [others, setOthers] = useState([])
  useEffect(() => {
    if (!request) return
    setTarget(null)
    let alive = true
    fsAlbumPersons().then(list => { if (alive) setOthers((list || []).filter(p => p.id !== request.id)) })
      .catch(error => { if (alive) Toast.show(error.message) })
    return () => { alive = false }
  }, [request])
  return <Dialog visible={!!request} title={`把「${request?.label}」并入`}
    content={<div className="person-merge">
      {!others.length && <div className="place-picker-tip">暂无其他人物可并入</div>}
      {others.map(p => <button key={p.id} className={target === p.id ? 'person-option active' : 'person-option'}
        onClick={() => setTarget(p.id)}>
        <UserOutline className="person-option-icon" />
        <span className="person-option-name">{p.name || `未命名 ${p.id}`}</span>
        <span className="person-option-count">{p.count} 张</span>
      </button>)}
      <div className="place-picker-tip">合并后当前人物消失，照片归入目标人物；可用「不是此人」再纠错</div>
    </div>}
    actions={[{ key: 'cancel', text: '取消' }, { key: 'ok', text: '合并', bold: true, disabled: target == null || !others.length }]}
    onAction={action => { if (action.key === 'ok') onConfirm(target); else onCancel() }}
    onClose={onCancel} />
}

// 证件标注：多选照片后选类别，人工标注是线性探针的训练样本（每类至少 3 张才训得起来）
const DOC_CLEAR = '__clear__'
function DocLabelPicker({ request, onCancel, onConfirm }) {
  const [target, setTarget] = useState(null)
  const [types, setTypes] = useState([])
  useEffect(() => {
    if (!request) return undefined
    setTarget(null)
    let alive = true
    fsAlbumDocTypes().then(list => { if (alive) setTypes(list || []) })
      .catch(error => { if (alive) Toast.show(error.message) })
    return () => { alive = false }
  }, [request])
  return <Dialog visible={!!request} title={`标注已选 ${request?.count ?? 0} 张照片`}
    content={<div className="person-merge">
      {!types.length && <div className="place-picker-tip">类别读取中…</div>}
      {types.map(type => <button key={type.doc} className={target === type.doc ? 'person-option active' : 'person-option'}
        onClick={() => setTarget(type.doc)}>
        <FileOutline className="person-option-icon" />
        <span className="person-option-name">{type.label}</span>
        <span className="person-option-count">已标 {type.samples}</span>
      </button>)}
      <button className={target === DOC_CLEAR ? 'person-option active' : 'person-option'}
        onClick={() => setTarget(DOC_CLEAR)}>
        <CloseOutline className="person-option-icon" />
        <span className="person-option-name">取消标注</span>
        <span className="person-option-count">恢复模型预测</span>
      </button>
      <div className="place-picker-tip">标注后夜间自动训练，同类照片会自动归进「证件」；标「非证件」可压住误报</div>
    </div>}
    actions={[{ key: 'cancel', text: '取消' }, { key: 'ok', text: '确定', bold: true, disabled: target == null }]}
    onAction={action => { if (action.key === 'ok') onConfirm(target); else onCancel() }}
    onClose={onCancel} />
}

// 移动目标选择器：可逐层浏览的目录树，选中一个文件夹后确认移动。
// 源文件夹自身及其后代禁选（后端同样校验）；根「存储设备」层不可作为目标（必须进某块盘）。
function MovePicker({ entries, onCancel, onConfirm }) {
  const [dir, setDir] = useState('')
  const [folders, setFolders] = useState([])
  const [loading, setLoading] = useState(false)
  const [moving, setMoving] = useState(false)
  useEffect(() => {
    let alive = true
    setLoading(true)
    api(`/api/fs/list?path=${encodeURIComponent(dir)}`)
      .then(list => { if (alive) setFolders(list.filter(item => item.dir)) })
      .catch(error => { if (alive) Toast.show(error.message) })
      .finally(() => { if (alive) setLoading(false) })
    return () => { alive = false }
  }, [dir])
  const blocked = folder => entries.some(entry => entry.dir
    && (folder.path === entry.path || folder.path.startsWith(entry.path + '/')))
  const crumbs = dir ? dir.split('/') : []
  return <Popup visible onMaskClick={moving ? undefined : onCancel} bodyClassName="move-popup">
    <div className="sheet-head">
      <strong>移动到…</strong>
      <Button size="mini" fill="none" disabled={moving} onClick={onCancel} aria-label="关闭"><CloseOutline /></Button>
    </div>
    <div className="move-crumbs">
      <button className={dir ? '' : 'active'} onClick={() => setDir('')}>存储设备</button>
      {crumbs.map((name, index) => {
        const path = crumbs.slice(0, index + 1).join('/')
        return <React.Fragment key={path}>
          <span>/</span>
          <button className={index === crumbs.length - 1 ? 'active' : ''} onClick={() => setDir(path)}>{name}</button>
        </React.Fragment>
      })}
    </div>
    <div className="move-list">
      {dir && <button className="move-item" onClick={() => setDir(dir.includes('/') ? dir.slice(0, dir.lastIndexOf('/')) : '')}>
        <LeftOutline /> 上级目录
      </button>}
      {folders.map(folder => <button key={folder.path} className="move-item" disabled={blocked(folder)}
        onClick={() => setDir(folder.path)}>
        <FolderOutline /> <span>{displayName(folder)}</span>
        {blocked(folder) && <em>不可移入自身</em>}
      </button>)}
      {!loading && !folders.length && <div className="empty-tip">此层级没有子文件夹</div>}
    </div>
    <div className="move-foot">
      <span>{moving ? '正在移动，跨盘复制较慢，请勿重复提交…' : dir ? `目标：${dir}` : '请先进入一块盘选择目标文件夹'}</span>
      <Button size="small" color="primary" loading={moving} disabled={!dir || moving}
        onClick={async () => {
          setMoving(true)
          try { await onConfirm(dir) } finally { setMoving(false) }
        }}>
        {moving ? '移动中' : `移动到此处（${entries.length} 项）`}
      </Button>
    </div>
  </Popup>
}

export default function FilesPage() {
  const [cwd, setCwd] = useState('')
  const [status, setStatus] = useState(null)
  const [entries, setEntries] = useState([])
  const [listError, setListError] = useState(null)
  const [loading, setLoading] = useState(false)
  const [progress, setProgress] = useState(null)
  const uploadAbortRef = useRef(null)
  const uploadCancelRef = useRef(false)
  const [preview, setPreview] = useState(null)
  const [videoRotate, setVideoRotate] = useState(0)
  const previewBodyRef = useRef(null)
  const previewVideoRef = useRef(null)
  // 预览图片捏合缩放：transform 直写 img.style（手势期间零 re-render），
  // zoomRef 为当前 {scale,tx,ty}，zoomGestRef 为手势基准，swipeBlockRef 屏蔽捏合后的误触右滑关闭
  const previewImgRef = useRef(null)
  const zoomRef = useRef({ scale: 1, tx: 0, ty: 0 })
  const zoomGestRef = useRef(null)
  const swipeBlockRef = useRef(false)
  const lastTapRef = useRef(0)
  const [creating, setCreating] = useState(false)
  const [folderName, setFolderName] = useState('')
  const mediaInputRef = useRef(null)
  const fileInputRef = useRef(null)
  const [pickerOpen, setPickerOpen] = useState(false)
  const gridThumbsRef = useRef(new Map()) // 目录网格懒加载缩略图缓存 path→objectURL
  // 分类过滤：category=null 显示全部；overrides 为 enrich 异步补判结果 {path: category}
  const [category, setCategory] = useState(null)
  const [overrides, setOverrides] = useState({})
  // EXIF 拍摄时间 {path: epoch millis}，enrich 异步返回；缺失时分组回退上传时间 mtime
  const [captureTimes, setCaptureTimes] = useState({})
  // 缩略图档位（小/中/大）：捏合或分段按钮切换，记忆在本地；宽屏列数更多
  const [tier, setTier] = useState(() => {
    const saved = localStorage.getItem('fs_album_tier')
    return TIERS.includes(saved) ? saved : 'm'
  })
  const [wide, setWide] = useState(() => window.matchMedia('(min-width: 768px)').matches)
  const [detailOpen, setDetailOpen] = useState(false)
  const pageRef = useRef(null)
  const pinchRef = useRef(null)
  const pinchedRef = useRef(false)
  // 多选模式：点「多选」或长按菜单里的「多选」进入，选中集为文件 path；实况配对视频随图片自动带上
  const [selecting, setSelecting] = useState(false)
  const [selected, setSelected] = useState(() => new Set())
  // 长按操作菜单 / 别名编辑 / 移动目标选择 / 统一回收站
  const [actionTarget, setActionTarget] = useState(null)
  const [aliasEdit, setAliasEdit] = useState(null)
  const [aliasValue, setAliasValue] = useState('')
  const [moveRequest, setMoveRequest] = useState(null)
  const [trashOpen, setTrashOpen] = useState(false)
  const [trashItems, setTrashItems] = useState([])
  const [trashLoading, setTrashLoading] = useState(false)
  const [livePlaying, setLivePlaying] = useState(false)
  const liveTimerRef = useRef(null)
  const liveVideoRef = useRef(null)
  // cwd 的同步真源：系统手势连续快速返回时，多个 app-back 会在 React 重渲染、
  // 重新注册监听器之前接连触发；若 goUp 读闭包里的旧 cwd，会反复算出同一上级而卡住。
  // 故用 ref 记录最新层级，navigateTo/goUp 每次同步改写，杜绝陈旧闭包。
  const cwdRef = useRef('')

  // 智能相册（仅存储设备根层）：albumView 切换 存储设备/地点/相似；albumBucket 为钻入的桶。
  // 照片来自后台 SQLite 索引（/api/fs/album/*），与目录浏览的 entries 相互独立。
  const [albumView, setAlbumView] = useState('all') // 'all' | 'place' | 'similar' | 'scene' | 'person' | 'doc'
  const [albumBuckets, setAlbumBuckets] = useState([])
  const [albumBucket, setAlbumBucket] = useState(null) // { type, key, label }
  const [albumPhotos, setAlbumPhotos] = useState([])
  const [albumLoading, setAlbumLoading] = useState(false)
  const [albumProgress, setAlbumProgress] = useState(null)
  const [albumError, setAlbumError] = useState(null)
  const [albumRetry, setAlbumRetry] = useState(0)
  const [albumTick, setAlbumTick] = useState(0) // 自增触发桶内照片重取（移动/删除/别名后刷新）
  const [unplacedDirs, setUnplacedDirs] = useState([]) // 「其他地点」钻入时的目录归集条
  const [placeRequest, setPlaceRequest] = useState(null) // {dir,count} 整目录归置 或 {rels,count} 选中打标
  const [renameRequest, setRenameRequest] = useState(null) // {id,name,count} 人物命名
  const [mergeRequest, setMergeRequest] = useState(null) // {id,label} 人物合并
  const [docLabelRequest, setDocLabelRequest] = useState(null) // {rels,count} 证件标注
  const albumSilentRef = useRef(false) // tick 刷新时置 true：桶内照片墙不卸载，保留滚动位置
  const albumThumbsRef = useRef(new Map()) // 懒加载缩略图缓存 rel→objectURL
  const albumBucketRef = useRef(null)
  albumBucketRef.current = albumBucket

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

  // 相册式日期分组：优先 EXIF 拍摄时间，无则回退上传时间；组间/组内均按时间倒序（最新在上）
  const groups = useMemo(() => {
    const byDay = new Map()
    gridEntries.filter(entry => !entry.dir).forEach(entry => {
      const time = captureTimes[entry.path] || entry.modified
      const day = dayStart(time)
      if (!byDay.has(day)) byDay.set(day, [])
      byDay.get(day).push({ entry, time })
    })
    return [...byDay.entries()].sort((a, b) => b[0] - a[0]).map(([day, items]) => ({
      day,
      items: items.sort((a, b) => b.time - a.time).map(item => item.entry),
    }))
  }, [gridEntries, captureTimes])
  const folders = useMemo(() => visibleEntries.filter(entry => entry.dir), [visibleEntries])
  const cols = TIER_COLS[wide ? 'wide' : 'narrow'][tier]

  // 智能相册钻入桶的日期分组：拍摄时间优先（索引已含 EXIF），无则回退上传时间
  const albumGroups = useMemo(() => {
    const byDay = new Map()
    albumPhotos.forEach(entry => {
      const time = entry.capture || entry.modified
      const day = dayStart(time)
      if (!byDay.has(day)) byDay.set(day, [])
      byDay.get(day).push({ entry, time })
    })
    return [...byDay.entries()].sort((a, b) => b[0] - a[0]).map(([day, items]) => ({
      day,
      items: items.sort((a, b) => b.time - a.time).map(item => item.entry),
    }))
  }, [albumPhotos])
  // 多选/批量下载的作用列表：钻入智能相册桶时为桶内照片，否则为当前目录条目
  const activeEntries = albumBucket ? albumPhotos : entries
  // 预览翻页序列：与屏幕上看到的顺序一致（按日期分组后展平），只含可预览的图片与视频
  const previewSequence = useMemo(() => {
    const source = albumBucket ? albumGroups : groups
    return source.flatMap(group => group.items).filter(entry => entry.kind === 'image' || entry.kind === 'video')
  }, [albumBucket, albumGroups, groups])

  const previewNav = useMemo(() => ({
    index: preview ? previewSequence.findIndex(item => item.path === preview.entry.path) : -1,
    total: previewSequence.length,
  }), [preview, previewSequence])

  const loadStatus = useCallback(async () => {
    try { setStatus(await api('/api/fs/status')) } catch (error) { Toast.show(error.message) }
  }, [])

  // silent=true 用于删除/移动/别名/恢复后的原位刷新：不置 loading（骨架屏不替换照片墙，
  // 墙面 DOM 不卸载、滚动位置保留），且复用仍在列表中的缩略图，只回收已移除条目、补拉缺失项
  const loadList = useCallback(async (path, { silent = false } = {}) => {
    if (!silent) setLoading(true)
    try {
      const list = await api(`/api/fs/list?path=${encodeURIComponent(path)}`)
      setEntries(list)
      setListError(null)
      const alive = new Set(list.filter(item => item.kind === 'image').map(item => item.path))
      gridThumbsRef.current.forEach((url, p) => {
        if (!alive.has(p)) { URL.revokeObjectURL(url); gridThumbsRef.current.delete(p) }
      })
      // tier2 异步补判（360/全景分类 + EXIF 拍摄时间）：不阻塞网格渲染；
      // 目录已切换则丢弃结果防串数据；失败静默（分类退化为 tier1，分组回退上传时间）
      fsEnrich(path)
        .then(view => {
          if (cwdRef.current !== path) return
          if (view?.captures?.length) {
            setCaptureTimes(prev => {
              const next = { ...prev }
              view.captures.forEach(item => { next[item.path] = item.time })
              return next
            })
          }
          if (view?.overrides?.length) {
            setOverrides(prev => {
              const next = { ...prev }
              view.overrides.forEach(item => { next[item.path] = item.category })
              return next
            })
          }
        })
        .catch(() => {})
    } catch (error) {
      // 读取失败不能画成「没有内容」：否则弱网/主机关机看起来像硬盘没插或文件夹空了
      setListError(error.message || '读取失败')
      setEntries([])
    } finally {
      if (!silent) setLoading(false)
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
    // 捏合/放大平移期间不触发右滑关闭：多指未全抬不算滑动结束；捏合刚结束消费一次屏蔽；
    // 放大态单指拖动是平移画面，同样放行不得关闭预览
    if (event.touches.length > 0) return
    if (swipeBlockRef.current) { swipeBlockRef.current = false; return }
    if (zoomRef.current.scale > 1) return
    if (swipeRight(event)) closePreview()
  }

  // 桌面端预览：左右方向键翻页、Esc 关闭（移动端用顶部翻页按钮与右滑关闭）
  useEffect(() => {
    if (!preview) return undefined
    const onKey = event => {
      if (event.key === 'ArrowLeft') stepPreview(-1)
      else if (event.key === 'ArrowRight') stepPreview(1)
      else if (event.key === 'Escape') closePreview()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [preview, previewSequence])

  // APP 壳返回键优先级链：预览层 > 多选 > 相册桶 > 相册分类视图 > 文件夹层级（事件由 App.jsx 派发）
  useEffect(() => {
    const onAppBack = event => {
      try {
        if (preview) { diag('appback:preview'); closePreview(); event.preventDefault(); return }
        if (selecting) { diag('appback:select'); exitSelect(); event.preventDefault(); return }
        if (albumBucket) { diag('appback:bucket'); setAlbumBucket(null); setAlbumPhotos([]); event.preventDefault(); return }
        if (albumView !== 'all') { diag('appback:albumview'); switchAlbumView('all'); event.preventDefault(); return }
        if (goUp()) { diag('appback:up'); event.preventDefault() } else diag('appback:pass')
      } catch (error) {
        diag(`appback:err:${error?.message}`)
      }
    }
    window.addEventListener('app-back', onAppBack)
    return () => window.removeEventListener('app-back', onAppBack)
  }, [preview, selecting, cwd, albumBucket, albumView])

  // 切目录时退出多选并重置分类过滤/拍摄时间，避免选中集/补判结果跨目录残留；
  // 进入具体目录时收起智能相册视图（回到根层默认展示存储设备）
  useEffect(() => {
    setSelecting(false)
    setSelected(new Set())
    setCategory(null)
    setOverrides({})
    setCaptureTimes({})
    setAlbumBucket(null)
    setAlbumPhotos([])
    if (cwd) setAlbumView('all')
  }, [cwd])

  // 切换智能相册视图：收起当前桶并清空懒加载缩略图缓存（释放上一视图内存）
  function switchAlbumView(view) {
    setAlbumView(view)
    setAlbumBucket(null)
    setAlbumPhotos([])
    setAlbumBuckets([])
    albumThumbsRef.current.forEach(url => URL.revokeObjectURL(url))
    albumThumbsRef.current.clear()
  }

  // 根层选了地点/相似/场景/人物时拉取分类桶 + 索引状态（建立中给出提示）；
  // 钻入返回（albumBucket 置空）时重取，归置/合并/命名后的桶计数与名称即时更新
  useEffect(() => {
    if (cwd || albumView === 'all' || albumBucket) return
    let alive = true
    setAlbumLoading(true)
    const req = albumView === 'place' ? fsAlbumPlaces()
      : albumView === 'scene' ? fsAlbumScenes()
      : albumView === 'person' ? fsAlbumPersons()
      : albumView === 'doc' ? fsAlbumDocuments()
      : fsAlbumSimilar()
    Promise.all([req, fsAlbumStatus().catch(() => null)])
      .then(([buckets, st]) => {
        if (!alive) return
        setAlbumBuckets(buckets || [])
        setAlbumProgress(st || null)
        setAlbumError(null)
      })
      .catch(error => { if (alive) { setAlbumBuckets([]); setAlbumError(error.message || '读取失败') } })
      .finally(() => { if (alive) setAlbumLoading(false) })
    return () => { alive = false }
  }, [cwd, albumView, albumBucket, albumRetry])

  // 钻入某个桶时拉取照片，映射成与目录条目同构的对象（path=rel），并补拍摄时间供预览详情用；
  // 操作后的 tick 刷新走静默模式（不置 albumLoading），照片墙不卸载、滚动位置保留
  useEffect(() => {
    if (!albumBucket) return
    let alive = true
    const silent = albumSilentRef.current
    albumSilentRef.current = false
    exitSelect()
    if (!silent) setAlbumLoading(true)
    const req = albumBucket.type === 'place'
      ? fsAlbumPhotosByPlace(albumBucket.key)
      : albumBucket.type === 'scene'
        ? fsAlbumPhotosByScene(albumBucket.key)
        : albumBucket.type === 'person'
          ? fsAlbumPhotosByPerson(albumBucket.key)
          : albumBucket.type === 'doc'
            ? fsAlbumPhotosByDoc(albumBucket.key)
            : fsAlbumPhotosByGroup(albumBucket.key)
    req.then(photos => {
      if (!alive) return
      const mapped = (photos || []).map(p => ({
        name: p.name, path: p.rel, dir: false, size: p.size, modified: p.modified,
        kind: 'image', alias: p.alias, capture: p.capture, place: p.place, group: p.group,
      }))
      setAlbumPhotos(mapped)
      setCaptureTimes(prev => {
        const next = { ...prev }
        mapped.forEach(p => { if (p.capture) next[p.path] = p.capture })
        return next
      })
    }).catch(error => { if (alive) Toast.show(error.message) })
      .finally(() => { if (alive && !silent) setAlbumLoading(false) })
    return () => { alive = false }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [albumBucket, albumTick])

  // 卸载时释放智能相册懒加载缩略图
  useEffect(() => () => {
    albumThumbsRef.current.forEach(url => URL.revokeObjectURL(url))
    albumThumbsRef.current.clear()
  }, [])

  // 「其他地点」钻入时拉取目录归集条（整批无定位的目录一眼看清），归置后随 tick 刷新
  const inUnplaced = albumBucket?.type === 'place' && albumBucket.key === '其他地点'
  useEffect(() => {
    if (!inUnplaced) { setUnplacedDirs([]); return }
    let alive = true
    fsAlbumUnplaced().then(dirs => { if (alive) setUnplacedDirs(dirs || []) })
      .catch(() => {})
    return () => { alive = false }
  }, [inUnplaced, albumTick])

  async function confirmPlace(place) {
    const request = placeRequest
    setPlaceRequest(null)
    if (!request) return
    try {
      const payload = request.dir != null ? { dir: request.dir, place } : { rels: request.rels, place }
      const result = await fsAlbumAssignPlace(payload)
      Toast.show({ icon: 'success', content: `已归置 ${result.updated} 张到「${result.place}」` })
      albumSilentRef.current = true
      setAlbumTick(t => t + 1)
    } catch (error) {
      Toast.show(error.message)
    }
  }

  async function confirmRename(name) {
    const request = renameRequest
    setRenameRequest(null)
    if (!request) return
    try {
      await fsAlbumPersonRename({ id: request.id, name })
      Toast.show({ icon: 'success', content: `已命名为「${name}」` })
      albumSilentRef.current = true
      setAlbumBucket(prev => prev && prev.type === 'person' && prev.key === request.id
        ? { ...prev, name, label: name } : prev)
    } catch (error) {
      Toast.show(error.message)
    }
  }

  async function confirmMerge(into) {
    const request = mergeRequest
    setMergeRequest(null)
    if (!request || into == null) return
    try {
      await fsAlbumPersonMerge({ from: request.id, into })
      Toast.show({ icon: 'success', content: '已合并' })
      setAlbumBucket(null)
      setAlbumPhotos([])
    } catch (error) {
      Toast.show(error.message)
    }
  }

  // 人脸纠错：把选中照片里归错人的脸移出到新人物（后端按 rel 批量重指派）
  async function reassignSelected() {
    const person = albumBucketRef.current
    if (!person || person.type !== 'person' || !selected.size) return
    const rels = [...selected]
    const ok = await Dialog.confirm({ content: `把已选 ${rels.length} 张照片中的脸移出「${person.label}」，归入新人物？` })
    if (!ok) return
    try {
      const result = await fsAlbumFaceReassign({ personId: person.key, rels })
      Toast.show({ icon: 'success', content: `已纠错 ${result.updated} 张` })
      exitSelect()
      albumSilentRef.current = true
      setAlbumTick(t => t + 1)
    } catch (error) {
      Toast.show(error.message)
    }
  }

  // 证件标注：已选照片写入人工标签（线性探针的训练样本）；取消标注即清空标签，回落到模型预测
  async function confirmDocLabel(label) {
    const request = docLabelRequest
    setDocLabelRequest(null)
    if (!request) return
    try {
      const result = await fsAlbumDocLabel({ rels: request.rels, label: label === DOC_CLEAR ? null : label })
      Toast.show({ icon: 'success', content: result.updated ? `已标注 ${result.updated} 张` : '未改动' })
      exitSelect()
      albumSilentRef.current = true
      setAlbumTick(t => t + 1)
    } catch (error) {
      Toast.show(error.message)
    }
  }

  // 宽屏判定：≥768px 用更多列，档位对应的列数查 TIER_COLS
  useEffect(() => {
    const mq = window.matchMedia('(min-width: 768px)')
    const onChange = event => setWide(event.matches)
    mq.addEventListener('change', onChange)
    return () => mq.removeEventListener('change', onChange)
  }, [])

  function applyTier(next) {
    if (!TIERS.includes(next) || next === tier) return
    setTier(next)
    localStorage.setItem('fs_album_tier', next)
    Toast.show({ content: `缩略图 · ${TIER_LABEL[next]}`, duration: 800 })
  }
  function stepTier(dir) {
    const index = TIERS.indexOf(tier) + dir
    if (index >= 0 && index < TIERS.length) applyTier(TIERS[index])
  }

  // 双指捏合调档位：间距比 >1.3 放大一档、<0.75 缩小一档，触发后以当前间距为新基准，
  // 一次连续捏合可跨多档；touch-action:pan-y 保留单指滚动、屏蔽浏览器原生缩放
  function touchDist(touches) {
    const dx = touches[0].clientX - touches[1].clientX
    const dy = touches[0].clientY - touches[1].clientY
    return Math.hypot(dx, dy)
  }
  function onWallTouchStart(event) {
    onTouchStart(event)
    if (event.touches.length === 2) {
      pinchRef.current = touchDist(event.touches)
      pinchedRef.current = false
    } else {
      pinchRef.current = null
      pinchedRef.current = false
    }
  }
  function onWallTouchMove(event) {
    if (!pinchRef.current || event.touches.length !== 2) return
    const dist = touchDist(event.touches)
    const ratio = dist / pinchRef.current
    if (ratio > 1.3) { stepTier(1); pinchRef.current = dist; pinchedRef.current = true }
    else if (ratio < 0.75) { stepTier(-1); pinchRef.current = dist; pinchedRef.current = true }
  }
  function onWallTouchEnd(event) {
    if (event.touches.length < 2) pinchRef.current = null
    if (pinchedRef.current) { pinchedRef.current = false; touchRef.current = null; return }
    onGridTouchEnd(event)
  }

  // 桌面 Ctrl+滚轮调档位（非 passive 才能 preventDefault 拦截浏览器缩放），累计阈值防抖
  useEffect(() => {
    const node = pageRef.current
    if (!node) return
    let acc = 0
    let last = 0
    const onWheel = event => {
      if (!event.ctrlKey) return
      event.preventDefault()
      const now = Date.now()
      if (now - last > 400) acc = 0
      last = now
      acc += event.deltaY
      if (acc > 60) { stepTier(-1); acc = 0 }
      else if (acc < -60) { stepTier(1); acc = 0 }
    }
    node.addEventListener('wheel', onWheel, { passive: false })
    return () => node.removeEventListener('wheel', onWheel)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [tier])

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
      loadList(cwdRef.current)
    } catch (error) {
      Toast.show(error.message)
    }
  }

  async function onUpload(event) {
    const picked = Array.from(event.target.files || [])
    event.target.value = ''
    if (picked.length) await runUpload(picked)
  }

  // 批量上传：目标目录在开批时锁定（期间用户可能已进别的目录），逐张进度 + 批次 x/y，
  // 可中途取消（已传完的保留），失败项汇总后一键重试，不再只弹一串 Toast 就丢失
  async function runUpload(picked) {
    const targetDir = cwdRef.current
    const existing = new Set(entries.filter(e => !e.dir).map(e => e.name))
    let policy = null // 本批记忆的策略：'overwrite' | 'skip'，未记忆则每次重名都问
    const failed = []
    uploadCancelRef.current = false
    for (let i = 0; i < picked.length; i++) {
      if (uploadCancelRef.current) break
      const file = picked[i]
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
      setProgress({ name: file.name, value: 0, index: i + 1, total: picked.length })
      try {
        await uploadFile(fsUploadUrl(targetDir, mode), file,
          value => setProgress(prev => (prev ? { ...prev, value } : prev)), true, uploadAbortRef)
        existing.add(file.name)
      } catch (error) {
        if (uploadCancelRef.current) break
        failed.push({ file, message: error.message })
      }
    }
    const cancelled = uploadCancelRef.current
    setProgress(null)
    uploadAbortRef.current = null
    loadList(cwdRef.current)
    loadStatus()
    if (failed.length) {
      const retry = await Dialog.confirm({
        title: `${failed.length} 个文件上传失败`,
        confirmText: '重试失败项',
        cancelText: '知道了',
        content: <div className="upload-fail-list">
          {failed.slice(0, 8).map(item => <div key={item.file.name}><b>{item.file.name}</b><span>{item.message}</span></div>)}
          {failed.length > 8 && <p>…等共 {failed.length} 个</p>}
        </div>,
      })
      if (retry) await runUpload(failed.map(item => item.file))
    } else if (cancelled) {
      Toast.show('已取消上传，已传完的文件保留')
    }
  }

  // 预览翻页：沿用屏幕上的顺序，切换时先收起当前层（释放 blob 与缩放态）再开下一张
  function stepPreview(delta) {
    const index = preview ? previewSequence.findIndex(item => item.path === preview.entry.path) : -1
    const next = index >= 0 ? previewSequence[index + delta] : null
    if (!next) return
    closePreview()
    openEntry(next)
  }

  function closePreview() {
    if (liveTimerRef.current) { clearTimeout(liveTimerRef.current); liveTimerRef.current = null }
    setLivePlaying(false)
    if (preview?.blob) URL.revokeObjectURL(preview.url)
    setPreview(null)
    setVideoRotate(0)
    setDetailOpen(false)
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

  // ===== 预览图片捏合缩放（1–5×）=====
  // 双指捏合以指心中点为锚缩放，放大后单指平移，双击在 1×↔2.5× 间切换；
  // transform 直写 img.style 避免每帧 re-render；.live-preview 的 touch-action:none
  // 已接管原生滚动/页面缩放，故无需 preventDefault（React 根监听为 passive 也拦不住）。
  function applyZoom(animate) {
    const img = previewImgRef.current
    if (!img) return
    const z = zoomRef.current
    img.style.transition = animate ? 'transform .22s ease' : ''
    img.style.transform = z.scale <= 1 ? '' : `translate(${z.tx}px, ${z.ty}px) scale(${z.scale})`
  }
  // 平移边界：放大溢出量的一半，保证画面边缘最多拉到视口边缘，不会把图拖飞
  function clampZoom() {
    const img = previewImgRef.current
    if (!img) return
    const z = zoomRef.current
    const box = img.parentElement.getBoundingClientRect()
    const maxX = Math.max(0, (img.offsetWidth * z.scale - box.width) / 2)
    const maxY = Math.max(0, (img.offsetHeight * z.scale - box.height) / 2)
    z.tx = Math.min(maxX, Math.max(-maxX, z.tx))
    z.ty = Math.min(maxY, Math.max(-maxY, z.ty))
  }
  function zoomAnchor(cx, cy, next) {
    const img = previewImgRef.current
    if (!img) return
    const z = zoomRef.current
    const box = img.parentElement.getBoundingClientRect()
    const mx = cx - (box.left + box.width / 2)
    const my = cy - (box.top + box.height / 2)
    const r = next / z.scale
    z.tx = z.tx * r + mx * (1 - r)
    z.ty = z.ty * r + my * (1 - r)
    z.scale = next
    clampZoom()
  }
  function toggleZoomAt(cx, cy) {
    const z = zoomRef.current
    if (z.scale > 1) { z.scale = 1; z.tx = 0; z.ty = 0; clampZoom() }
    else zoomAnchor(cx, cy, 2.5)
    applyZoom(true)
  }
  function onZoomTouchStart(event) {
    const z = zoomRef.current
    if (event.touches.length === 2) {
      // 双指按下：取消实况按住播放，记录捏合基准（当前间距/缩放/位移）
      stopLivePlayback()
      const a = event.touches[0], b = event.touches[1]
      zoomGestRef.current = {
        mode: 'pinch', pinched: true, time: Date.now(),
        dist: Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY),
        scale: z.scale, tx: z.tx, ty: z.ty,
      }
      return
    }
    const t = event.touches[0]
    if (z.scale > 1) {
      zoomGestRef.current = { mode: 'pan', x: t.clientX, y: t.clientY, tx: z.tx, ty: z.ty, time: Date.now(), pinched: false }
      return
    }
    // 未放大：单指按下延续实况照片「按住播放」，快速轻点两下切换放大
    zoomGestRef.current = { mode: 'tap', x: t.clientX, y: t.clientY, time: Date.now(), pinched: false }
    if (preview?.liveEntry) startLivePlayback()
  }
  function onZoomTouchMove(event) {
    const g = zoomGestRef.current
    if (!g) return
    const z = zoomRef.current
    if (g.mode === 'pinch' && event.touches.length === 2) {
      const a = event.touches[0], b = event.touches[1]
      const dist = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY)
      if (!g.dist) return
      const next = Math.min(5, Math.max(1, g.scale * dist / g.dist))
      const img = previewImgRef.current
      if (!img) return
      const box = img.parentElement.getBoundingClientRect()
      const mx = (a.clientX + b.clientX) / 2 - (box.left + box.width / 2)
      const my = (a.clientY + b.clientY) / 2 - (box.top + box.height / 2)
      const r = next / g.scale
      z.scale = next
      z.tx = g.tx * r + mx * (1 - r)
      z.ty = g.ty * r + my * (1 - r)
      clampZoom()
      applyZoom(false)
    } else if (g.mode === 'pan' && event.touches.length === 1) {
      const t = event.touches[0]
      z.tx = g.tx + (t.clientX - g.x)
      z.ty = g.ty + (t.clientY - g.y)
      clampZoom()
      applyZoom(false)
    }
  }
  function onZoomTouchEnd(event) {
    const g = zoomGestRef.current
    const z = zoomRef.current
    if (!g) { if (preview?.liveEntry) stopLivePlayback(); return }
    if (g.mode === 'pinch') {
      if (event.touches.length === 1) {
        // 一指先抬起：余指转为平移基准，本次手势仍屏蔽右滑关闭
        const t = event.touches[0]
        zoomGestRef.current = { mode: 'pan', x: t.clientX, y: t.clientY, tx: z.tx, ty: z.ty, time: Date.now(), pinched: true }
        return
      }
      zoomGestRef.current = null
      swipeBlockRef.current = true
      if (z.scale < 1.05) { z.scale = 1; z.tx = 0; z.ty = 0 }
      clampZoom()
      applyZoom(true)
      return
    }
    if (g.mode === 'pan') {
      if (event.touches.length > 0) return
      zoomGestRef.current = null
      if (g.pinched) swipeBlockRef.current = true
      detectDoubleTap(event, g)
      clampZoom()
      applyZoom(true)
      return
    }
    // tap：实况松手停播；轻点两下切换缩放（放大态的轻点走 pan 分支同样识别）
    zoomGestRef.current = null
    if (preview?.liveEntry) stopLivePlayback()
    if (event.touches.length > 0) return
    detectDoubleTap(event, g)
  }
  function detectDoubleTap(event, g) {
    const t = event.changedTouches[0]
    if (!t || Date.now() - g.time >= 300) return
    if (Math.hypot(t.clientX - g.x, t.clientY - g.y) >= 12) return
    const now = Date.now()
    if (now - lastTapRef.current < 320) { lastTapRef.current = 0; toggleZoomAt(t.clientX, t.clientY) }
    else lastTapRef.current = now
  }
  function onZoomTouchCancel() {
    zoomGestRef.current = null
    if (preview?.liveEntry) stopLivePlayback()
    const z = zoomRef.current
    if (z.scale < 1.05) { z.scale = 1; z.tx = 0; z.ty = 0 }
    clampZoom()
    applyZoom(true)
  }
  // 换图/关预览时复位缩放（React 复用同一 img 元素，直写的 transform 不会自动清除）
  useEffect(() => {
    zoomRef.current = { scale: 1, tx: 0, ty: 0 }
    zoomGestRef.current = null
    swipeBlockRef.current = false
    lastTapRef.current = 0
    const img = previewImgRef.current
    if (img) { img.style.transform = ''; img.style.transition = '' }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [preview?.url])

  async function openEntry(entry) {
    if (entry.dir) { navigateTo(entry.path); return }
    if (entry.kind === 'image') {
      // 先开预览层再拉图：慢链路下整图要数秒，先下载完才开层会让点击长时间零反馈
      setPreview({ entry, url: null, kind: 'image', blob: false, loading: true,
        liveEntry: livePairs[entry.path] || null, liveUrl: null })
      try {
        const blob = await apiBlob(fsPreviewUrl(entry.path))
        const url = URL.createObjectURL(blob)
        setPreview(prev => {
          if (prev?.entry?.path !== entry.path) { URL.revokeObjectURL(url); return prev }
          return { ...prev, url, blob: true, loading: false }
        })
      } catch (error) {
        setPreview(prev => prev?.entry?.path === entry.path
          ? { ...prev, loading: false, error: error.message || '加载失败' } : prev)
      }
      return
    }
    try {
      if (entry.kind === 'video') {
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

  const chosenEntries = () => {
    const byPath = new Map(activeEntries.map(entry => [entry.path, entry]))
    return [...selected].map(path => byPath.get(path)).filter(Boolean)
  }

  // 移动/删除图片时自动带上实况配对视频，避免拆散一对 LivePhoto
  function withLivePairs(list) {
    const out = [...list]
    list.forEach(entry => {
      const live = livePairs[entry.path]
      if (live && !out.some(item => item.path === live.path)) out.push(live)
    })
    return out
  }

  function openAliasEdit(entry) {
    setAliasEdit(entry)
    setAliasValue(entry.alias || '')
  }

  async function saveAlias() {
    try {
      const value = aliasValue.trim()
      await fsAlias(aliasEdit.path, value || null)
      setAliasEdit(null)
      Toast.show(value ? '别名已更新' : '别名已清除，恢复显示真实名称')
      loadList(cwdRef.current, { silent: true })
      if (albumBucketRef.current) { albumSilentRef.current = true; setAlbumTick(t => t + 1) }
    } catch (error) {
      Toast.show(error.message)
    }
  }

  async function confirmMove(target) {
    const list = moveRequest.entries
    try {
      await fsMove(list.map(entry => entry.path), target)
      setMoveRequest(null)
      exitSelect()
      Toast.show(`已移动 ${list.length} 项`)
      loadList(cwdRef.current, { silent: true })
      if (albumBucketRef.current) { albumSilentRef.current = true; setAlbumTick(t => t + 1) }
      loadStatus()
    } catch (error) {
      Toast.show(error.message)
    }
  }

  async function deleteEntries(list) {
    const withLive = withLivePairs(list)
    const confirmed = await Dialog.confirm({
      content: `删除 ${withLive.length} 项？将移入回收站，可随时恢复或彻底删除`,
    })
    if (!confirmed) return
    try {
      await fsDelete(withLive.map(entry => entry.path))
      exitSelect()
      Toast.show('已移入回收站')
      loadList(cwdRef.current, { silent: true })
      if (albumBucketRef.current) { albumSilentRef.current = true; setAlbumTick(t => t + 1) }
      loadStatus()
    } catch (error) {
      Toast.show(error.message)
    }
  }

  const loadTrash = useCallback(async () => {
    setTrashLoading(true)
    try { setTrashItems(await fsTrash()) } catch (error) { Toast.show(error.message) } finally { setTrashLoading(false) }
  }, [])

  function openTrash() {
    setTrashOpen(true)
    loadTrash()
  }

  async function restoreItem(item) {
    try {
      await fsTrashRestore(item.id)
      Toast.show(`「${item.name}」已恢复到原位置`)
      loadTrash()
      loadList(cwdRef.current, { silent: true })
      if (albumBucketRef.current) { albumSilentRef.current = true; setAlbumTick(t => t + 1) }
      loadStatus()
    } catch (error) {
      Toast.show(error.message)
    }
  }

  async function purgeItem(item) {
    const confirmed = await Dialog.confirm({ content: `彻底删除「${item.name}」？此操作不可恢复` })
    if (!confirmed) return
    try {
      await fsTrashPurge(item.id)
      Toast.show('已彻底删除')
      loadTrash()
      loadStatus()
    } catch (error) {
      Toast.show(error.message)
    }
  }

  async function emptyTrash() {
    const confirmed = await Dialog.confirm({
      content: `清空回收站（${trashItems.length} 项）？全部彻底删除，不可恢复`,
    })
    if (!confirmed) return
    try {
      await fsTrashEmpty()
      Toast.show('回收站已清空')
      loadTrash()
      loadStatus()
    } catch (error) {
      Toast.show(error.message)
    }
  }

  // 长按菜单动作分发：移动/改别名/删除作用于长按项；「多选」保留原相册式批量交互
  function onActionPick(key) {
    const entry = actionTarget
    setActionTarget(null)
    if (!entry) return
    // 从预览层发起的操作先收起预览，避免弹窗叠在预览上、或删除后仍停在已不存在的照片
    if (preview?.entry?.path === entry.path) closePreview()
    if (key === 'move') setMoveRequest({ entries: withLivePairs([entry]) })
    else if (key === 'alias') openAliasEdit(entry)
    else if (key === 'delete') deleteEntries([entry])
    else if (key === 'select') enterSelect(entry)
  }

  async function downloadSelected() {
    const byPath = new Map(activeEntries.map(entry => [entry.path, entry]))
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

  return <div className="files-page" ref={pageRef}>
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
      <Button size="mini" fill="none" onClick={openTrash}><DeleteOutline /> 回收站</Button>
      {/* 缩略图规格：小/中/大 三档，与双指捏合同步；桌面也可 Ctrl+滚轮 */}
      <div className="tier-switch" role="group" aria-label="缩略图大小">
        {TIERS.map(key => <button key={key} className={`tier-btn${tier === key ? ' active' : ''}`}
          aria-pressed={tier === key} onClick={() => applyTier(key)}>{TIER_LABEL[key]}</button>)}
      </div>
      {/* 微信式上传：先选类型再调起对应系统选择器，照片/视频走缩略图墙，文件走 SAF 列表 */}
      <input ref={mediaInputRef} type="file" multiple accept="image/*,video/*" hidden onChange={onUpload} />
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

    {/* 智能相册分类选择器：仅存储设备根层显示，切换 存储设备/地点/相似/场景/人物/证件 */}
    {!cwd && <div className="album-classify-bar" role="group" aria-label="智能分类">
      <button className={albumView === 'all' ? 'active' : ''} onClick={() => switchAlbumView('all')}>
        <FolderOutline className="classify-icon" /> 存储设备
      </button>
      <button className={albumView === 'place' ? 'active' : ''} onClick={() => switchAlbumView('place')}>
        <GlobalOutline className="classify-icon" /> 地点
      </button>
      <button className={albumView === 'similar' ? 'active' : ''} onClick={() => switchAlbumView('similar')}>
        <PictureOutline className="classify-icon" /> 相似
      </button>
      <button className={albumView === 'scene' ? 'active' : ''} onClick={() => switchAlbumView('scene')}>
        <CameraOutline className="classify-icon" /> 场景
      </button>
      <button className={albumView === 'person' ? 'active' : ''} onClick={() => switchAlbumView('person')}>
        <UserOutline className="classify-icon" /> 人物
      </button>
      <button className={albumView === 'doc' ? 'active' : ''} onClick={() => switchAlbumView('doc')}>
        <FileOutline className="classify-icon" /> 证件
      </button>
    </div>}

    {cwd && <CategoryBar counts={counts} active={category} onPick={pickCategory} />}

    {creating && <div className="folder-create">
      <Input placeholder="文件夹名称" value={folderName} onChange={setFolderName} />
      <Button size="small" color="primary" onClick={createFolder}>创建</Button>
      <Button size="small" onClick={() => setCreating(false)}>取消</Button>
    </div>}

    {progress && <div className="upload-progress">
      <span>{progress.total > 1 ? `第 ${progress.index}/${progress.total} 张 · ` : ''}{progress.name}</span>
      <ProgressBar percent={Math.round(progress.value * 100)} />
      <Button size="small" fill="none" onClick={() => {
        uploadCancelRef.current = true
        uploadAbortRef.current?.abort()
      }}>取消上传</Button>
    </div>}

    {(loading || albumLoading) && <div className="album-skeleton" style={{ '--cols': cols }} aria-hidden="true">
      {Array.from({ length: cols * 3 }).map((_, index) =>
        <span key={index} className="sk-tile" style={{ animationDelay: `${(index % cols) * 70}ms` }} />)}
    </div>}

    {(cwd || albumView === 'all') && !loading && !albumLoading && <div className="album-wall" style={{ '--cols': cols }}
      onTouchStart={onWallTouchStart} onTouchMove={onWallTouchMove} onTouchEnd={onWallTouchEnd}
      onTouchCancel={() => { touchRef.current = null; pinchRef.current = null }}>
      {!category && folders.length > 0 && groups.length > 0 && <div className="folder-strip">
        {folders.map(folder => <FolderButton key={folder.path} folder={folder} variant="chip"
          onOpen={entry => navigateTo(entry.path)} onLongPress={setActionTarget} />)}
      </div>}
      {!category && folders.length > 0 && groups.length === 0 && <div className="folder-grid">
        {folders.map(folder => <FolderButton key={folder.path} folder={folder} variant="tile"
          onOpen={entry => navigateTo(entry.path)} onLongPress={setActionTarget} />)}
      </div>}
      {groups.map((group, index) => {
        const label = dayLabel(group.day)
        return <section className="album-group" key={group.day} style={{ '--gi': Math.min(index, 6) }}>
          <header className="album-day">
            <span className="day-title">{label.base}</span>
            {label.tag && <em className="day-tag">{label.tag}</em>}
            <span className="day-week">{label.week}</span>
            <span className="day-count">{group.items.length} 项</span>
          </header>
          <div className="album-grid">
            {group.items.map(entry => <LazyAlbumTile key={entry.path} entry={entry} cache={gridThumbsRef.current}
              live={!!livePairs[entry.path]} selecting={selecting} selected={selected.has(entry.path)}
              onOpen={openEntry} onToggleSelect={toggleSelect} onLongPress={setActionTarget} />)}
          </div>
        </section>
      })}
      {!entries.length && !progress && listError && <LoadFailed error={listError} onRetry={() => loadList(cwdRef.current)} />}
      {!entries.length && !progress && !listError && <div className="empty-tip">{cwd ? '此文件夹为空，点击“上传”添加照片或视频，或“新建”创建文件夹' : '暂无可浏览的存储设备，请确认硬盘已插入主机'}</div>}
      {category && entries.length > 0 && !groups.length && <div className="empty-tip">该分类下暂无内容，切换其它分类或返回全部查看</div>}
    </div>}

    {/* 智能相册·分类桶网格（地点/相似）：封面 + 名称 + 数量，点击钻入 */}
    {!cwd && albumView !== 'all' && !albumBucket && !albumLoading && <div className="bucket-wall">
      <AlbumProgressTip status={albumProgress} />
      {albumBuckets.map(bucket => {
        const label = albumView === 'place' ? bucket.place
          : albumView === 'scene' ? bucket.label
          : albumView === 'person' ? (bucket.name || `未命名 ${bucket.id}`)
          : albumView === 'doc' ? bucket.label
          : `相似组 ${bucket.group}`
        const key = albumView === 'place' ? bucket.place
          : albumView === 'scene' ? bucket.scene
          : albumView === 'person' ? bucket.id
          : albumView === 'doc' ? bucket.doc
          : bucket.group
        return <BucketCard key={String(key)} coverRel={bucket.coverRel} label={label} count={bucket.count}
          cache={albumThumbsRef.current} onOpen={() => setAlbumBucket({ type: albumView, key, label, name: bucket.name })} />
      })}
      {!albumBuckets.length && albumError && <LoadFailed error={albumError} onRetry={() => setAlbumRetry(n => n + 1)} />}
      {!albumBuckets.length && !albumError && <div className="empty-tip">{albumEmptyTip(albumView, albumProgress)}</div>}
    </div>}

    {/* 智能相册·桶内照片墙：按拍摄日期分组，复用相册瓷砖的预览/长按/多选交互 */}
    {!cwd && albumBucket && !albumLoading && <div className="album-wall album-drill" style={{ '--cols': cols }}
      onTouchStart={onWallTouchStart} onTouchMove={onWallTouchMove} onTouchEnd={onWallTouchEnd}
      onTouchCancel={() => { touchRef.current = null; pinchRef.current = null }}>
      <div className="drill-head">
        <Button size="mini" fill="none" onClick={() => { setAlbumBucket(null); setAlbumPhotos([]) }}>
          <LeftOutline /> {albumView === 'place' ? '地点' : albumView === 'scene' ? '场景' : albumView === 'person' ? '人物' : albumView === 'doc' ? '证件' : '相似'}
        </Button>
        <strong>{albumBucket.label}</strong>
        <span className="drill-count">{albumPhotos.length} 项</span>
        {!selecting && albumBucket.type === 'person' && <>
          <Button size="mini" fill="none" onClick={() => setRenameRequest({ id: albumBucket.key, name: albumBucket.name, count: albumPhotos.length })}>
            <EditSOutline /> 命名
          </Button>
          <Button size="mini" fill="none" onClick={() => setMergeRequest({ id: albumBucket.key, label: albumBucket.label })}>
            <ArrowsAltOutline /> 合并
          </Button>
        </>}
        {!selecting && albumPhotos.length > 0 && <Button size="mini" fill="none" onClick={() => setSelecting(true)}>
          <CheckOutline /> 多选
        </Button>}
      </div>
      {inUnplaced && unplacedDirs.length > 0 && <div className="unplaced-dirs">
        <div className="unplaced-dirs-tip">这些目录的照片整批无定位，可整组归置地点：</div>
        {unplacedDirs.map(d => <div className="unplaced-dir" key={d.dir}>
          <span className="unplaced-dir-name" title={d.dir}>{d.dir || '根目录'}</span>
          <span className="unplaced-dir-count">{d.count} 张</span>
          <Button size="mini" color="primary" fill="outline"
            onClick={() => setPlaceRequest({ dir: d.dir, count: d.count })}>归置</Button>
        </div>)}
      </div>}
      {albumGroups.map((group, index) => {
        const label = dayLabel(group.day)
        return <section className="album-group" key={group.day} style={{ '--gi': Math.min(index, 6) }}>
          <header className="album-day">
            <span className="day-title">{label.base}</span>
            {label.tag && <em className="day-tag">{label.tag}</em>}
            <span className="day-week">{label.week}</span>
            <span className="day-count">{group.items.length} 项</span>
          </header>
          <div className="album-grid">
            {group.items.map(entry => <LazyAlbumTile key={entry.path} entry={entry} cache={albumThumbsRef.current}
              live={false} selecting={selecting} selected={selected.has(entry.path)}
              onOpen={openEntry} onToggleSelect={toggleSelect} onLongPress={setActionTarget} />)}
          </div>
        </section>
      })}
      {!albumPhotos.length && <div className="empty-tip">该分类下暂无照片</div>}
    </div>}

    {selecting && <div className="select-bar">
      <span className="select-count">已选 {selected.size} 项{selected.size ? ` · ${formatSize(activeEntries.filter(entry => selected.has(entry.path)).reduce((sum, entry) => sum + (entry.size || 0), 0))}` : ''}</span>
      <Button size="small" fill="none" onClick={exitSelect}>取消</Button>
      <Button size="small" fill="none" disabled={!activeEntries.length}
        onClick={() => setSelected(activeEntries.every(entry => selected.has(entry.path))
          ? new Set() : new Set(activeEntries.map(entry => entry.path)))}>
        {activeEntries.length && activeEntries.every(entry => selected.has(entry.path)) ? '取消全选' : `全选 ${activeEntries.length}`}
      </Button>
      <Button size="small" color="primary" disabled={!selected.size} onClick={downloadSelected}><DownlandOutline /> 下载</Button>
      <Button size="small" disabled={!selected.size} onClick={() => setMoveRequest({ entries: withLivePairs(chosenEntries()) })}><ArrowsAltOutline /> 移动</Button>
      {inUnplaced && <Button size="small" disabled={!selected.size}
        onClick={() => setPlaceRequest({ rels: [...selected], count: selected.size })}><GlobalOutline /> 指定地点</Button>}
      {albumBucket?.type === 'person' && <Button size="small" disabled={!selected.size}
        onClick={reassignSelected}><UserOutline /> 不是此人</Button>}
      {albumBucket && <Button size="small" disabled={!selected.size}
        onClick={() => setDocLabelRequest({ rels: [...selected], count: selected.size })}><FileOutline /> 标注证件</Button>}
      <Button size="small" color="danger" className="select-danger" disabled={!selected.size}
        onClick={() => deleteEntries(chosenEntries())}><DeleteOutline /> 删除</Button>
    </div>}

    <Popup visible={!!preview} onMaskClick={closePreview} bodyClassName="preview-popup album-preview">
      <div className="album-preview-inner" onTouchStart={onTouchStart} onTouchEnd={onPreviewTouchEnd}
        onTouchCancel={() => { touchRef.current = null }}>
      <div className="preview-top">
        <Button size="small" fill="none" onClick={closePreview} aria-label="关闭预览"><CloseOutline /></Button>
        {previewNav.total > 1 && <div className="preview-nav">
          <Button size="small" fill="none" disabled={previewNav.index <= 0}
            onClick={() => stepPreview(-1)} aria-label="上一张"><LeftOutline /></Button>
          <span>{previewNav.index + 1} / {previewNav.total}</span>
          <Button size="small" fill="none" disabled={previewNav.index >= previewNav.total - 1}
            onClick={() => stepPreview(1)} aria-label="下一张"><RightOutline /></Button>
        </div>}
        {preview?.kind === 'video' && (
          <Button size="small" fill="none" aria-label="旋转画面" onClick={() => setVideoRotate(r => (r + 90) % 360)}>
            <RedoOutline style={{ transform: `rotate(${videoRotate}deg)`, transition: 'transform .25s' }} />
          </Button>
        )}
      </div>
      <div className="preview-body" ref={previewBodyRef}>
        {preview?.kind === 'image' && (preview.loading
          ? <div className="preview-loading"><DotLoading color="primary" /> 正在加载原图…</div>
          : preview.error
            ? <div className="video-error">
              <p>图片加载失败：{preview.error}</p>
              <Button size="small" color="primary" onClick={() => openEntry(preview.entry)}>重试</Button>
            </div>
            : <div className="live-preview"
              onTouchStart={onZoomTouchStart} onTouchMove={onZoomTouchMove}
              onTouchEnd={onZoomTouchEnd} onTouchCancel={onZoomTouchCancel}
              onMouseDown={preview.liveEntry ? startLivePlayback : undefined}
              onMouseUp={preview.liveEntry ? stopLivePlayback : undefined}
              onMouseLeave={preview.liveEntry ? stopLivePlayback : undefined}>
              <img ref={previewImgRef} src={preview.url} alt={preview.entry.name} style={livePlaying ? { visibility: 'hidden' } : undefined} />
              {/* 按住属用户手势，不受自动播放静音限制，勿改回 muted */}
              {preview.liveEntry && <video ref={liveVideoRef} src={preview.liveUrl || undefined}
                className="live-video" loop playsInline preload="none"
                style={{ display: livePlaying ? 'block' : 'none' }} />}
              {preview.liveEntry && !livePlaying && <span className="live-hint">LIVE · 按住播放</span>}
            </div>)}
        {preview?.kind === 'video' && (preview.videoError
          ? <div className="video-error">
            <p>该视频的编码可能不支持在线播放（如 H.265/HEVC）</p>
            <Button size="small" color="primary" onClick={() => download(preview.entry)}>下载后观看</Button>
          </div>
          : <video ref={previewVideoRef} src={preview.url} controls playsInline preload="metadata"
            onError={() => setPreview(prev => ({ ...prev, videoError: true }))} />)}
        {preview?.kind === 'pdf' && <iframe src={preview.url} title={preview.entry.name} />}
      </div>
      {/* 底部详情栏：文件名 + 拍摄/上传时间 + 大小 + 下载；「详情」展开完整元信息 */}
      {preview && <div className="album-detail">
        <div className="detail-main">
          <div className="detail-text">
            <strong title={preview.entry.name}>{displayName(preview.entry)}</strong>
            <span>{captureTimes[preview.entry.path]
              ? `拍摄于 ${fmtDateTime(captureTimes[preview.entry.path])}`
              : `上传于 ${fmtDateTime(preview.entry.modified)}`} · {formatSize(preview.entry.size)}</span>
          </div>
          <Button size="small" color="primary" onClick={() => download(preview.entry)}><DownlandOutline /> 下载</Button>
          <Button size="small" fill="none" onClick={() => setActionTarget(preview.entry)}><MoreOutline /> 更多</Button>
          <Button size="small" fill="none" className="detail-toggle" aria-expanded={detailOpen}
            onClick={() => setDetailOpen(open => !open)}>详情</Button>
        </div>
        {detailOpen && <div className="detail-panel">
          <div><span>位置</span><b>{preview.entry.path}</b></div>
          <div><span>大小</span><b>{formatSize(preview.entry.size)}（{preview.entry.size.toLocaleString()} 字节）</b></div>
          <div><span>类型</span><b>{{ image: '图片', video: '视频', pdf: 'PDF 文档', audio: '音频' }[preview.entry.kind] || '文件'}</b></div>
          <div><span>拍摄时间</span><b>{captureTimes[preview.entry.path] ? fmtDateTime(captureTimes[preview.entry.path]) : '未含 EXIF 拍摄信息'}</b></div>
          <div><span>上传时间</span><b>{fmtDateTime(preview.entry.modified)}</b></div>
          {preview.liveEntry && <div><span>实况配对</span><b>{preview.liveEntry.name}（按住画面播放）</b></div>}
        </div>}
      </div>}
      </div>
    </Popup>

    <ActionSheet visible={pickerOpen} cancelText="取消"
      actions={[{ text: '照片/视频', key: 'media' }, { text: '文件', key: 'file' }]}
      onClose={() => setPickerOpen(false)}
      onAction={action => {
        setPickerOpen(false)
        if (action.key === 'media') mediaInputRef.current?.click()
        else fileInputRef.current?.click()
      }} />

    {/* 长按操作菜单：文件夹与文件通用；「多选」仅文件提供（保留相册式批量交互） */}
    <ActionSheet visible={!!actionTarget} cancelText="取消"
      extra={actionTarget ? displayName(actionTarget) : ''}
      actions={[
        { text: '移动', key: 'move' },
        { text: '修改别名', key: 'alias' },
        { text: '删除', key: 'delete', danger: true },
        ...(actionTarget && !actionTarget.dir ? [{ text: '多选', key: 'select' }] : []),
      ]}
      onClose={() => setActionTarget(null)}
      onAction={action => onActionPick(action.key)} />

    {/* 别名编辑：只改 APP 内显示名，磁盘真实路径/文件名不变 */}
    <Popup visible={!!aliasEdit} onMaskClick={() => setAliasEdit(null)} bodyClassName="alias-popup">
      <div className="sheet-head">
        <strong>修改别名</strong>
        <Button size="mini" fill="none" onClick={() => setAliasEdit(null)} aria-label="关闭"><CloseOutline /></Button>
      </div>
      <div className="alias-body">
        <span className="alias-real">真实名称：{aliasEdit?.name}</span>
        <Input placeholder="输入别名（留空保存即恢复真实名称）" value={aliasValue} onChange={setAliasValue}
          onEnterPress={saveAlias} clearable />
        <div className="alias-actions">
          <Button size="small" color="primary" onClick={saveAlias}>保存</Button>
          <Button size="small" fill="none" onClick={() => setAliasEdit(null)}>取消</Button>
        </div>
        <p className="settings-tip">别名仅影响 APP 内显示，电脑直连硬盘看到的仍是真实名称；下载与预览不受影响。</p>
      </div>
    </Popup>

    {moveRequest && <MovePicker entries={moveRequest.entries}
      onCancel={() => setMoveRequest(null)} onConfirm={confirmMove} />}

    <PlacePicker request={placeRequest} onCancel={() => setPlaceRequest(null)} onConfirm={confirmPlace} />

    <PersonRename request={renameRequest} onCancel={() => setRenameRequest(null)} onConfirm={confirmRename} />

    <PersonMerge request={mergeRequest} onCancel={() => setMergeRequest(null)} onConfirm={confirmMerge} />

    <DocLabelPicker request={docLabelRequest} onCancel={() => setDocLabelRequest(null)} onConfirm={confirmDocLabel} />

    {/* 统一回收站：聚合所有在线盘的删除项，可恢复/彻底删除/清空 */}
    <Popup visible={trashOpen} onMaskClick={() => setTrashOpen(false)} bodyClassName="trash-popup">
      <div className="sheet-head">
        <strong>回收站</strong>
        <Button size="mini" color="danger" fill="none" disabled={!trashItems.length} onClick={emptyTrash}>清空</Button>
        <Button size="mini" fill="none" onClick={() => setTrashOpen(false)} aria-label="关闭"><CloseOutline /></Button>
      </div>
      <div className="trash-list">
        {trashItems.map(item => <div className="trash-item" key={item.id}>
          <div className="trash-info">
            <strong>{item.dir && <FolderOutline className="trash-dir-icon" />}{item.name}</strong>
            <span>原位置：{item.originalPath}</span>
            <span>{fmtDateTime(item.deletedAt)} · {item.deletedBy || '未知'} · {formatSize(item.size)} · {item.drive}</span>
          </div>
          <div className="trash-actions">
            <Button size="mini" color="primary" fill="none" onClick={() => restoreItem(item)}>恢复</Button>
            <Button size="mini" color="danger" fill="none" onClick={() => purgeItem(item)}>彻底删除</Button>
          </div>
        </div>)}
        {!trashLoading && !trashItems.length && <div className="empty-tip">回收站为空</div>}
        {trashLoading && <div className="empty-tip">加载中…</div>}
      </div>
    </Popup>
  </div>
}
