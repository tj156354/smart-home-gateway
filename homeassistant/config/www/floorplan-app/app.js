/* ===========================================================
 * 2.5D 户型图 App - 主逻辑
 * - 手势：单指平移 / 双指缩放+旋转 / 滚轮缩放
 * - 主页：设备小圆点（只显示状态）+ 房间热区（点击下钻）
 * - 下钻：放大到该房间，底部弹层显示并控制该空间设备
 * - 数据：优先复用父级 HA 连接(hass)，回退 REST（自动复用登录态）
 * =========================================================== */
(function () {
  'use strict';
  const CFG = window.FLOORPLAN_CONFIG || {};

  /* ---------------- DOM ---------------- */
  const viewport = document.getElementById('viewport');
  const stage    = document.getElementById('stage');
  const img      = document.getElementById('floorplan');
  const overlay  = document.getElementById('overlay');
  const connEl   = document.getElementById('conn');
  const toastEl  = document.getElementById('toast');
  const hintEl   = document.getElementById('hint');
  const sheet    = document.getElementById('sheet');
  const mask     = document.getElementById('mask');
  const sheetTitle = document.getElementById('sheet-title');
  const sheetBody  = document.getElementById('sheet-body');

  /* ---------------- 变换状态 ---------------- */
  const view = { s: 1, rot: 0, tx: 0, ty: 0 };
  const SIDEPAD = 100;                   // 左侧房间列表占位宽度
  let natW = 1000, natH = 1000;         // 图片原始尺寸
  let fitScale = 1;                      // 全图适配缩放
  let minScale = 0.3, maxScale = 8;

  /* ---------------- 运行态 ---------------- */
  const roomEls = {};                   // roomId -> element
  const markerEls = {};                 // entity -> element
  const roomListEls = {};               // roomId -> 侧栏列表项
  let stateMap = {};                    // entity -> {state, attributes}
  let currentRoom = null;               // 当前打开的房间对象
  let debugMode = false;

  /* ===========================================================
   * 一、Home Assistant API（自动获取登录 token）
   * =========================================================== */
  let tokensObj = null;
  function readHassTokens() {
    try {
      const raw = localStorage.getItem('hassTokens');
      if (raw) return JSON.parse(raw);
    } catch (e) {}
    // 兜底：扫描所有 localStorage，找包含 access_token 的值
    try {
      for (let i = 0; i < localStorage.length; i++) {
        const v = localStorage.getItem(localStorage.key(i));
        if (v && v.indexOf('access_token') > -1 && v.indexOf('refresh_token') > -1) {
          return JSON.parse(v);
        }
      }
    } catch (e) {}
    return null;
  }

  async function refreshToken(t) {
    const body = new URLSearchParams();
    body.set('grant_type', 'refresh_token');
    body.set('refresh_token', t.refresh_token);
    body.set('client_id', t.clientId || (location.origin + '/'));
    const r = await fetch('/auth/token', { method: 'POST', body });
    if (!r.ok) throw new Error('refresh failed ' + r.status);
    const data = await r.json();
    t.access_token = data.access_token;
    t.expires = Date.now() + (data.expires_in || 1800) * 1000;
    try { localStorage.setItem('hassTokens', JSON.stringify(t)); } catch (e) {}
    return t.access_token;
  }

  async function getToken() {
    if (CFG.token) return CFG.token;                 // 可在 config.js 配长期令牌
    if (!tokensObj) tokensObj = readHassTokens();
    if (!tokensObj || !tokensObj.access_token) throw new Error('NO_TOKEN');
    if (tokensObj.expires && Date.now() > tokensObj.expires - 60000 && tokensObj.refresh_token) {
      return await refreshToken(tokensObj);
    }
    return tokensObj.access_token;
  }

  async function api(path, opts, retry) {
    const token = await getToken();
    opts = opts || {};
    opts.headers = Object.assign({ Authorization: 'Bearer ' + token }, opts.headers || {});
    const r = await fetch(path, opts);
    if (r.status === 401 && !retry && tokensObj && tokensObj.refresh_token) {
      tokensObj.expires = 0;                          // 强制刷新后重试一次
      return api(path, opts, true);
    }
    if (!r.ok) throw new Error('HTTP ' + r.status);
    return r;
  }

  // 优先从父级 HA 页面拿到 hass 对象（同源，手机/电脑都通用，无需 token）
  function findHass() {
    try {
      let w = window;
      for (let i = 0; i < 6 && w; i++) {
        const el = w.document && w.document.querySelector && w.document.querySelector('home-assistant');
        if (el && el.hass) return el.hass;
        if (w.parent === w) break;
        w = w.parent;
      }
    } catch (e) {}
    return null;
  }

  async function fetchStates() {
    const hass = findHass();
    if (hass && hass.states) {
      return Object.keys(hass.states).map(function (k) { return hass.states[k]; });
    }
    const r = await api('/api/states');
    return r.json();
  }
  async function callService(domain, service, entity) {
    const hass = findHass();
    if (hass && hass.callService) {
      return hass.callService(domain, service, { entity_id: entity });
    }
    return api('/api/services/' + domain + '/' + service, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ entity_id: entity })
    });
  }

  /* ===========================================================
   * 二、变换与手势
   * =========================================================== */
  function rotVec(v, rad) {
    const c = Math.cos(rad), s = Math.sin(rad);
    return { x: v.x * c - v.y * s, y: v.x * s + v.y * c };
  }
  const clamp = (v, a, b) => Math.max(a, Math.min(b, v));
  const dist = (a, b) => Math.hypot(a.x - b.x, a.y - b.y);
  const angle = (a, b) => Math.atan2(b.y - a.y, b.x - a.x);

  function apply(animate) {
    stage.classList.toggle('animate', !!animate);
    stage.style.transform =
      'translate(' + view.tx + 'px,' + view.ty + 'px) scale(' + view.s + ') rotate(' + view.rot + 'deg)';
  }

  function computeFit() {
    const vw = window.innerWidth - SIDEPAD, vh = window.innerHeight;
    fitScale = Math.min(vw / natW, vh / natH) * 0.94;
    minScale = fitScale * 0.5;
    maxScale = fitScale * 10;
  }
  function fitView(animate) {
    computeFit();
    const vw = window.innerWidth, vh = window.innerHeight;
    view.s = fitScale; view.rot = 0;
    view.tx = SIDEPAD + (vw - SIDEPAD - fitScale * natW) / 2;
    view.ty = (vh - fitScale * natH) / 2;
    apply(animate);
  }

  function focusRoom(room) {
    const r = room.hotspot;
    const cx = (r.left + r.width / 2) / 100 * natW;
    const cy = (r.top + r.height / 2) / 100 * natH;
    const vw = window.innerWidth, vh = window.innerHeight;
    const rw = r.width / 100 * natW, rh = r.height / 100 * natH;
    const availH = vh * 0.42;                 // 底部弹层占下半，留上半展示房间
    let s = Math.min(vw * 0.85 / rw, availH * 0.85 / rh);
    s = clamp(s, fitScale, maxScale);
    view.s = s; view.rot = 0;
    view.tx = SIDEPAD + (vw - SIDEPAD) / 2 - s * cx;
    view.ty = vh * 0.28 - s * cy;
    apply(true);
  }

  // 屏幕坐标 -> 图片百分比
  function screenToPercent(x, y) {
    const d = { x: x - view.tx, y: y - view.ty };
    const inv = rotVec(d, -view.rot * Math.PI / 180);
    return { x: inv.x / view.s / natW * 100, y: inv.y / view.s / natH * 100 };
  }

  function zoomBy(f) {
    const piv = { x: window.innerWidth / 2, y: window.innerHeight / 2 };
    const ns = clamp(view.s * f, minScale, maxScale); f = ns / view.s;
    view.tx = f * (view.tx - piv.x) + piv.x;
    view.ty = f * (view.ty - piv.y) + piv.y;
    view.s = ns; apply(true);
  }
  function rotateBy(deg) {
    const piv = { x: window.innerWidth / 2, y: window.innerHeight / 2 };
    const rr = rotVec({ x: view.tx - piv.x, y: view.ty - piv.y }, deg * Math.PI / 180);
    view.tx = rr.x + piv.x; view.ty = rr.y + piv.y;
    view.rot += deg; apply(true);
  }

  /* ---- 指针手势 ---- */
  const pointers = new Map();
  let tap = null;

  viewport.addEventListener('pointerdown', function (e) {
    viewport.setPointerCapture(e.pointerId);
    pointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
    stage.classList.remove('animate');
    if (pointers.size === 1) {
      tap = { x0: e.clientX, y0: e.clientY, t: Date.now(), moved: false };
    } else if (tap) {
      tap.moved = true;                       // 多指 → 不算点击
    }
  });

  viewport.addEventListener('pointermove', function (e) {
    if (!pointers.has(e.pointerId)) return;
    const cur = { x: e.clientX, y: e.clientY };
    if (pointers.size === 1) {
      const prev = pointers.get(e.pointerId);
      view.tx += cur.x - prev.x;
      view.ty += cur.y - prev.y;
      if (tap && Math.hypot(cur.x - tap.x0, cur.y - tap.y0) > 10) tap.moved = true;
      pointers.set(e.pointerId, cur);
      apply(false);
    } else if (pointers.size >= 2) {
      const ids = [...pointers.keys()].slice(0, 2);
      const oldA = pointers.get(ids[0]), oldB = pointers.get(ids[1]);
      const newA = ids[0] === e.pointerId ? cur : oldA;
      const newB = ids[1] === e.pointerId ? cur : oldB;
      pinch(oldA, oldB, newA, newB);
      pointers.set(e.pointerId, cur);
    }
  });

  function pinch(oldA, oldB, newA, newB) {
    const oMid = { x: (oldA.x + oldB.x) / 2, y: (oldA.y + oldB.y) / 2 };
    const nMid = { x: (newA.x + newB.x) / 2, y: (newA.y + newB.y) / 2 };
    const oD = dist(oldA, oldB), nD = dist(newA, newB);
    let a = oD > 0 ? nD / oD : 1;
    const phi = angle(newA, newB) - angle(oldA, oldB);
    const ns = clamp(view.s * a, minScale, maxScale); a = ns / view.s;
    const rr = rotVec({ x: view.tx - oMid.x, y: view.ty - oMid.y }, phi);
    view.tx = a * rr.x + oMid.x + (nMid.x - oMid.x);
    view.ty = a * rr.y + oMid.y + (nMid.y - oMid.y);
    view.s = ns;
    view.rot += phi * 180 / Math.PI;
    apply(false);
  }

  function endPointer(e) {
    if (!pointers.has(e.pointerId)) return;
    pointers.delete(e.pointerId);
    try { viewport.releasePointerCapture(e.pointerId); } catch (err) {}
    if (pointers.size === 0) {
      if (tap && !tap.moved && Date.now() - tap.t < 400) handleTap(tap.x0, tap.y0);
      tap = null;
    }
  }
  viewport.addEventListener('pointerup', endPointer);
  viewport.addEventListener('pointercancel', endPointer);

  viewport.addEventListener('wheel', function (e) {
    e.preventDefault();
    const piv = { x: e.clientX, y: e.clientY };
    const f0 = e.deltaY < 0 ? 1.12 : 1 / 1.12;
    const ns = clamp(view.s * f0, minScale, maxScale); const f = ns / view.s;
    view.tx = f * (view.tx - piv.x) + piv.x;
    view.ty = f * (view.ty - piv.y) + piv.y;
    view.s = ns; apply(false);
  }, { passive: false });

  /* ---- 点击处理：调试取坐标 / 命中房间（带就近容错） ---- */
  function handleTap(x, y) {
    const p = screenToPercent(x, y);
    if (debugMode) {
      showToast('top: ' + p.y.toFixed(1) + '%   left: ' + p.x.toFixed(1) + '%');
      return;
    }
    let hit = null, hitArea = Infinity;
    (CFG.rooms || []).forEach(function (rm) {
      const h = rm.hotspot;
      if (p.x >= h.left && p.x <= h.left + h.width && p.y >= h.top && p.y <= h.top + h.height) {
        const area = h.width * h.height;
        if (area < hitArea) { hitArea = area; hit = rm; }
      }
    });
    if (!hit) {
      // 没直接命中：找中心最近且在阈值内的房间，降低误点难度
      let best = null, bestD = Infinity;
      (CFG.rooms || []).forEach(function (rm) {
        const h = rm.hotspot;
        const cx = h.left + h.width / 2, cy = h.top + h.height / 2;
        const d = Math.hypot(p.x - cx, p.y - cy);
        if (d < bestD) { bestD = d; best = rm; }
      });
      if (best && bestD < 14) hit = best;
    }
    if (hit) openRoom(hit);
  }

  /* ===========================================================
   * 三、覆盖层（房间热区 + 设备圆点）
   * =========================================================== */
  function buildOverlay() {
    overlay.innerHTML = '';
    (CFG.rooms || []).forEach(function (rm) {
      const el = document.createElement('div');
      el.className = 'room';
      el.style.left = rm.hotspot.left + '%';
      el.style.top = rm.hotspot.top + '%';
      el.style.width = rm.hotspot.width + '%';
      el.style.height = rm.hotspot.height + '%';
      el.style.pointerEvents = 'none';
      const nm = document.createElement('span');
      nm.className = 'room-name'; nm.textContent = rm.name;
      el.appendChild(nm);
      const cnt = (rm.devices || []).filter(function (d) { return d.type !== 'sensor'; }).length;
      if (cnt > 0) {
        const b = document.createElement('div');
        b.className = 'room-badge'; b.textContent = cnt;
        el.appendChild(b);
      }
      overlay.appendChild(el);
      roomEls[rm.id] = el;
    });
    (CFG.markers || []).forEach(function (m) {
      const el = document.createElement('div');
      el.className = 'marker';
      el.style.left = m.left + '%';
      el.style.top = m.top + '%';
      overlay.appendChild(el);
      markerEls[m.entity] = el;
    });
  }

  // 构建左侧房间列表（不用点图，直接选房间）
  function buildRoomList() {
    const rl = document.getElementById('roomlist');
    if (!rl) return;
    rl.innerHTML = '';
    (CFG.rooms || []).forEach(function (rm) {
      const item = document.createElement('div');
      item.className = 'rl-item';
      const cnt = (rm.devices || []).filter(function (d) { return d.type !== 'sensor'; }).length;
      item.innerHTML =
        '<div class="rl-dot"></div>' +
        '<div class="rl-name">' + rm.name + '</div>' +
        (cnt > 0 ? '<span class="rl-badge">' + cnt + '</span>' : '');
      item.addEventListener('click', function () { openRoom(rm); });
      rl.appendChild(item);
      roomListEls[rm.id] = item;
    });
  }

  function refreshRoomList() {
    (CFG.rooms || []).forEach(function (rm) {
      const item = roomListEls[rm.id]; if (!item) return;
      const anyOn = (rm.devices || []).some(function (d) {
        return d.type === 'switch' && isOn(d.entity);
      });
      item.classList.toggle('has-on', anyOn);
    });
  }

  function isOn(entity) {
    const s = stateMap[entity];
    return s && s.state === 'on';
  }

  function refreshMarkers() {
    Object.keys(markerEls).forEach(function (ent) {
      markerEls[ent].classList.toggle('on', isOn(ent));
    });
  }

  /* ===========================================================
   * 四、房间弹层
   * =========================================================== */
  function iconFor(dev) {
    if (dev.type === 'sensor') return '📊';
    const n = (dev.name || '') + ' ' + dev.entity;
    if (/灯|light/i.test(n)) return '💡';
    if (/插座|plug|cha_zuo/i.test(n)) return '🔌';
    return '🔘';
  }

  function renderSheet(room) {
    sheetTitle.textContent = room.name;
    const devs = room.devices || [];
    if (!devs.length) {
      sheetBody.innerHTML = '<div class="empty">该空间暂无接入设备<br>后续添加设备后会自动出现</div>';
      return;
    }
    sheetBody.innerHTML = '';
    devs.forEach(function (d) {
      const st = stateMap[d.entity];
      const row = document.createElement('div');
      row.className = 'dev';
      if (d.type === 'switch') {
        const on = st && st.state === 'on';
        row.classList.toggle('on', on);
        row.innerHTML =
          '<div class="dev-ic">' + iconFor(d) + '</div>' +
          '<div class="dev-info"><div class="dev-name">' + d.name + '</div>' +
          '<div class="dev-sub">' + (st ? (on ? '已开启' : '已关闭') : '离线') + '</div></div>';
        const tg = document.createElement('div');
        tg.className = 'toggle' + (on ? ' on' : '');
        tg.addEventListener('click', function () {
          tg.classList.add('pending');
          tg.classList.toggle('on');                 // 乐观反馈
          const domain = d.entity.split('.')[0];
          callService(domain, 'toggle', d.entity)
            .then(function () { setTimeout(pollOnce, 600); })
            .catch(function () { tg.classList.remove('pending'); });
        });
        row.appendChild(tg);
      } else {
        let val = st ? st.state : '—';
        if (st && !isNaN(parseFloat(val))) val = parseFloat(val).toString();
        row.innerHTML =
          '<div class="dev-ic">' + iconFor(d) + '</div>' +
          '<div class="dev-info"><div class="dev-name">' + d.name + '</div></div>' +
          '<div class="dev-val">' + val + '<small>' + (d.unit || '') + '</small></div>';
      }
      sheetBody.appendChild(row);
    });
  }

  function openRoom(room) {
    currentRoom = room;
    Object.values(roomEls).forEach(function (e) { e.classList.remove('active'); });
    Object.values(roomListEls).forEach(function (e) { e.classList.remove('active'); });
    if (roomEls[room.id]) roomEls[room.id].classList.add('active');
    if (roomListEls[room.id]) roomListEls[room.id].classList.add('active');
    focusRoom(room);
    renderSheet(room);
    sheet.classList.remove('hidden');
    mask.classList.remove('hidden');
    hintEl.style.opacity = '0';
  }
  function closeRoom() {
    currentRoom = null;
    Object.values(roomEls).forEach(function (e) { e.classList.remove('active'); });
    Object.values(roomListEls).forEach(function (e) { e.classList.remove('active'); });
    sheet.classList.add('hidden');
    mask.classList.add('hidden');
    hintEl.style.opacity = '1';
    fitView(true);
  }
  document.getElementById('sheet-close').addEventListener('click', closeRoom);
  mask.addEventListener('click', closeRoom);

  /* ===========================================================
   * 五、工具按钮
   * =========================================================== */
  document.getElementById('tools').addEventListener('click', function (e) {
    const btn = e.target.closest('.tool'); if (!btn) return;
    switch (btn.dataset.act) {
      case 'zoomin': zoomBy(1.3); break;
      case 'zoomout': zoomBy(1 / 1.3); break;
      case 'rotate': rotateBy(90); break;
      case 'reset': if (currentRoom) closeRoom(); else fitView(true); break;
      case 'debug':
        debugMode = !debugMode;
        btn.classList.toggle('on', debugMode);
        showToast(debugMode ? '调试开启：点图片显示坐标' : '调试关闭');
        break;
    }
  });

  let toastTimer = null;
  function showToast(msg) {
    toastEl.textContent = msg;
    toastEl.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { toastEl.classList.remove('show'); }, 2200);
  }

  /* ===========================================================
   * 六、状态轮询
   * =========================================================== */
  async function pollOnce() {
    try {
      const arr = await fetchStates();
      const map = {};
      arr.forEach(function (s) { map[s.entity_id] = s; });
      stateMap = map;
      connEl.textContent = '已连接';
      connEl.className = 'conn ok';
      refreshMarkers();
      refreshRoomList();
      if (currentRoom) renderSheet(currentRoom);
    } catch (err) {
      if (String(err.message).indexOf('NO_TOKEN') > -1) {
        connEl.textContent = '请在 HA 内打开';
      } else {
        connEl.textContent = '连接失败';
      }
      connEl.className = 'conn err';
    }
  }
  function startPolling() {
    pollOnce();
    setInterval(pollOnce, CFG.pollInterval || 4000);
  }

  /* ===========================================================
   * 七、初始化
   * =========================================================== */
  window.addEventListener('resize', function () {
    computeFit();
    if (!currentRoom) fitView(false);
  });

  img.addEventListener('load', function () {
    natW = img.naturalWidth || 1000;
    natH = img.naturalHeight || 1000;
    stage.style.width = natW + 'px';
    stage.style.height = natH + 'px';
    buildOverlay();
    buildRoomList();
    fitView(false);
    startPolling();
    setTimeout(function () { hintEl.style.opacity = '0'; }, 6000);
  });
  img.addEventListener('error', function () {
    connEl.textContent = '图片加载失败';
    connEl.className = 'conn err';
  });
  img.src = CFG.image || '/local/floorplan.png';
})();
