(function () {
  'use strict';
  var HZ = window.HZ || {};
  var still = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  var MONO = 'ui-monospace,SFMono-Regular,Menlo,Consolas,monospace';
  var SANS = getComputedStyle(document.body).fontFamily;

  /* seeded random so every visit draws the same thread and body */
  var seed = 7;
  function rnd() { seed = (seed * 16807) % 2147483647; return seed / 2147483647; }

  function fit(cv) {
    var dpr = Math.min(window.devicePixelRatio || 1, 2), W = cv.clientWidth, H = cv.clientHeight;
    if (cv.width !== Math.round(W * dpr) || cv.height !== Math.round(H * dpr)) { cv.width = Math.round(W * dpr); cv.height = Math.round(H * dpr); }
    var c = cv.getContext('2d'); c.setTransform(dpr, 0, 0, dpr, 0, 0); c.clearRect(0, 0, W, H);
    return { c: c, W: W, H: H };
  }

  /* ---------- hero: the continuity thread ---------- */
  var thread = document.getElementById('thread'), pts = [];
  for (var i = 0; i < 1500; i++) pts.push({ u: rnd(), s: rnd() * 2 - 1, j: rnd(), r: rnd() });
  var NOW = 0.72, ramp = [[94, 94, 91], [185, 185, 181], [217, 195, 160], [255, 174, 43]];
  function col(u) {
    var x = Math.min(u / NOW, 1) * 3, k = Math.min(Math.floor(x), 2), f = x - k, a = ramp[k], b = ramp[k + 1];
    return [a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f, a[2] + (b[2] - a[2]) * f];
  }
  function drawThread(t) {
    if (!thread) return;
    var g = fit(thread), c = g.c, W = g.W, H = g.H;
    var narrow = W < 700, mid = narrow ? 0.085 : 0.36;
    function y(u, s, k) {
      return H * mid + (Math.sin(u * 5.2 + t * 0.00022) * H * 0.1 + Math.sin(u * 1.7 - t * 0.00013) * H * 0.07) * (narrow ? 0.45 : 1) +
        s * H * (0.03 + 0.09 * Math.pow(u, 1.6)) * (0.6 + 0.4 * Math.sin(t * 0.0004 + k * 6));
    }
    for (var n = 0; n < pts.length; n++) {
      var p = pts[n], rgb = col(p.u), fut = p.u > NOW;
      var a = fut ? Math.max(0, 0.55 - (p.u - NOW) * 2.2) : 0.25 + 0.6 * (p.u / NOW);
      c.fillStyle = 'rgba(' + (rgb[0] | 0) + ',' + (rgb[1] | 0) + ',' + (rgb[2] | 0) + ',' + (a * (0.5 + 0.5 * p.r)).toFixed(3) + ')';
      c.beginPath(); c.arc(p.u * W, y(p.u, p.s, p.j), 0.6 + p.r * (fut ? 1 : 1.6), 0, 6.283); c.fill();
    }
    c.strokeStyle = 'rgba(236,236,233,0.28)'; c.lineWidth = 1; c.beginPath();
    var u;
    for (u = 0.02; u <= NOW + 0.0001; u += 0.035) { if (u === 0.02) c.moveTo(u * W, y(u, 0, 0)); else c.lineTo(u * W, y(u, 0, 0)); }
    c.stroke();
    for (u = 0.02; u <= NOW + 0.0001; u += 0.035) { var q = col(u); c.fillStyle = 'rgb(' + (q[0] | 0) + ',' + (q[1] | 0) + ',' + (q[2] | 0) + ')'; c.fillRect(u * W - 3, y(u, 0, 0) - 3, 6, 6); }
    var nx = NOW * W, ny = y(NOW, 0, 0), pulse = 6 + 4 * Math.sin(t * 0.003);
    c.strokeStyle = 'rgba(255,174,43,0.5)'; c.beginPath(); c.arc(nx, ny, 10 + pulse, 0, 6.283); c.stroke();
    c.fillStyle = '#FFAE2B'; c.beginPath(); c.arc(nx, ny, 6, 0, 6.283); c.fill();
    c.setLineDash([3, 6]); c.strokeStyle = 'rgba(236,236,233,0.18)'; c.beginPath(); c.moveTo(nx, 40); c.lineTo(nx, H * (mid + 0.26)); c.stroke(); c.setLineDash([]);
    c.fillStyle = 'rgba(236,236,233,0.7)'; c.font = '12px ' + MONO; c.fillText(HZ.now || 'now', nx + 10, 60);
  }

  /* ---------- embodiment: a point-cloud body that follows the pointer ---------- */
  var stage = document.getElementById('stage'), bodyCv = document.getElementById('body');
  var W8 = [5, 1, 2, 9, 2, 2, 1.6, 2, 1.6, 2.6, 2, 2.6, 2], tot = 0, body = [];
  for (i = 0; i < W8.length; i++) tot += W8[i];
  for (i = 0; i < 1800; i++) {
    var uu = rnd() * tot, ci = 0; while (uu > W8[ci]) { uu -= W8[ci]; ci++; }
    var ang = rnd() * 6.283, d = Math.sqrt(rnd());
    body.push({ c: ci, k: rnd(), ox: Math.cos(ang) * d, oy: Math.sin(ang) * d, r: rnd() });
  }
  var ptr = null, aim = { x: -0.5, y: 0.3 };
  function rig(tx, ty, t) {
    var sin = Math.sin, cos = Math.cos, lean = Math.max(-0.14, Math.min(0.14, tx * 0.22));
    function rot(x, y, a) { return [x * cos(a) - y * sin(a), x * sin(a) + y * cos(a)]; }
    var breathe = sin(t * 0.0011) * 0.004, hip = [lean * 0.06, 0.51];
    var nk = rot(0, -0.28 - breathe, lean), neck = [hip[0] + nk[0], hip[1] + nk[1]];
    var look = Math.max(-0.35, Math.min(0.35, Math.atan2(tx - neck[0], -(ty - neck[1]) + 0.4) * 0.5));
    var hd = rot(0, -0.085, lean + look), head = [neck[0] + hd[0], neck[1] + hd[1]];
    var sh = rot(0.13, 0, lean), sL = [neck[0] - sh[0], neck[1] - sh[1] + 0.02], sR = [neck[0] + sh[0], neck[1] + sh[1] + 0.02];
    function ik(s0, tgt, side) {
      var L1 = 0.16, L2 = 0.15, dx = tgt[0] - s0[0], dy = tgt[1] - s0[1], dd = Math.hypot(dx, dy);
      var dm = Math.min(Math.max(dd, 0.05), L1 + L2 - 0.005); dx *= dm / (dd || 1); dy *= dm / (dd || 1);
      var a = Math.atan2(dy, dx), cA = Math.acos(Math.max(-1, Math.min(1, (L1 * L1 + dm * dm - L2 * L2) / (2 * L1 * dm))));
      return [[s0[0] + L1 * cos(a + side * cA), s0[1] + L1 * sin(a + side * cA)], [s0[0] + dx, s0[1] + dy]];
    }
    var reachL = tx < neck[0], sway = sin(t * 0.0009) * 0.02;
    var restL = [sL[0] - 0.05, sL[1] + 0.3 + sway], restR = [sR[0] + 0.05, sR[1] + 0.3 - sway];
    var L = ik(sL, reachL ? [tx, ty] : restL, reachL ? 1 : -1), Rr = ik(sR, reachL ? restR : [tx, ty], reachL ? -1 : 1);
    var hL0 = [hip[0] - 0.065, hip[1] + 0.03], hR0 = [hip[0] + 0.065, hip[1] + 0.03];
    var caps = [[head, head, 0.062], [neck, [head[0] * 0.4 + neck[0] * 0.6, head[1] * 0.4 + neck[1] * 0.6], 0.024], [sL, sR, 0.04],
      [[neck[0], neck[1] + 0.03], hip, 0.1], [[hip[0] - 0.07, hip[1]], [hip[0] + 0.07, hip[1]], 0.055],
      [sL, L[0], 0.034], [L[0], L[1], 0.028], [sR, Rr[0], 0.034], [Rr[0], Rr[1], 0.028],
      [hL0, [-0.075, 0.76], 0.045], [[-0.075, 0.76], [-0.08, 0.97], 0.034], [hR0, [0.075, 0.76], 0.045], [[0.075, 0.76], [0.08, 0.97], 0.034]];
    return { caps: caps, head: head, heart: [(neck[0] + hip[0]) / 2 * 0.6 + neck[0] * 0.4, neck[1] + 0.07] };
  }
  function drawBody(t) {
    if (!bodyCv) return;
    var g = fit(bodyCv), c = g.c, W = g.W, H = g.H;
    var top = H * 0.08, cx = W * (W < 640 ? 0.64 : 0.66), sc = Math.min(H * 0.84, W * 0.95);
    function P(x, y) { return [cx + x * sc, top + y * sc]; }
    var goal = ptr ? { x: (ptr.x - cx) / sc, y: (ptr.y - top) / sc } : { x: -0.45 + Math.sin(t * 0.0004) * 0.08, y: 0.3 + Math.sin(t * 0.0007) * 0.12 };
    aim.x += (goal.x - aim.x) * (still ? 1 : 0.08); aim.y += (goal.y - aim.y) * (still ? 1 : 0.08);
    var R = rig(aim.x, aim.y, t), head = P(R.head[0], R.head[1]), heart = P(R.heart[0], R.heart[1]);
    var users = HZ.uses || [], ux = W * 0.09;
    users.forEach(function (us, k) {
      var uy = H * (0.2 + k * 0.2), tx = k % 2 ? heart : head, c1x = ux + (tx[0] - ux) * 0.45, c2x = ux + (tx[0] - ux) * 0.7;
      c.strokeStyle = 'rgba(236,236,233,0.16)'; c.lineWidth = 1; c.beginPath(); c.moveTo(ux, uy); c.bezierCurveTo(c1x, uy, c2x, tx[1], tx[0], tx[1]); c.stroke();
      for (var m = 0; m < 3; m++) {
        var q = ((t * 0.00012 + k * 0.27 + m / 3) % 1), o = 1 - q;
        var bx = o * o * o * ux + 3 * o * o * q * c1x + 3 * o * q * q * c2x + q * q * q * tx[0];
        var by = o * o * o * uy + 3 * o * o * q * uy + 3 * o * q * q * tx[1] + q * q * q * tx[1];
        c.fillStyle = 'rgba(255,174,43,' + (0.25 + 0.75 * Math.sin(q * Math.PI)).toFixed(2) + ')'; c.beginPath(); c.arc(bx, by, 2.2, 0, 6.283); c.fill();
      }
      c.fillStyle = '#ECECE9'; c.beginPath(); c.arc(ux, uy, 5, 0, 6.283); c.fill();
      c.strokeStyle = 'rgba(255,174,43,0.55)'; c.beginPath(); c.arc(ux, uy, 11, 0, 6.283); c.stroke();
      if (W >= 560) {
        c.fillStyle = '#ECECE9'; c.font = '600 14px ' + SANS; c.fillText(us[0], ux + 20, uy - 2);
        c.fillStyle = '#8A8A86'; c.font = '11.5px ' + MONO; c.fillText(us[1], ux + 20, uy + 15);
      }
    });
    for (var n = 0; n < body.length; n++) {
      var p = body[n], cap = R.caps[p.c], A = cap[0], B = cap[1], r = cap[2];
      var x0 = A[0] + (B[0] - A[0]) * p.k + p.ox * r, y0 = A[1] + (B[1] - A[1]) * p.k + p.oy * r, xy = P(x0, y0);
      var core = (p.c === 3 && p.k < 0.45 && Math.hypot(p.ox, p.oy) < 0.6) || (p.c === 0 && Math.hypot(p.ox, p.oy) < 0.5);
      c.fillStyle = core ? 'rgba(255,174,43,' + (0.55 + 0.45 * p.r).toFixed(2) + ')' : 'rgba(' + (y0 < 0.5 ? '217,195,160' : '185,185,181') + ',' + (0.25 + 0.55 * p.r).toFixed(2) + ')';
      c.beginPath(); c.arc(xy[0], xy[1], 0.6 + p.r * 1.3, 0, 6.283); c.fill();
    }
    var pulse = 0.5 + 0.5 * Math.sin(t * 0.0025);
    [head, heart].forEach(function (q) { c.strokeStyle = 'rgba(255,174,43,' + (0.2 + 0.3 * pulse).toFixed(2) + ')'; c.beginPath(); c.arc(q[0], q[1], 16 + 6 * pulse, 0, 6.283); c.stroke(); });
    if (ptr) { c.strokeStyle = 'rgba(255,174,43,0.6)'; c.beginPath(); c.arc(ptr.x, ptr.y, 9, 0, 6.283); c.stroke(); }
  }
  if (stage) {
    var setPtr = function (e) { var b = bodyCv.getBoundingClientRect(); ptr = { x: e.clientX - b.left, y: e.clientY - b.top }; if (still) drawBody(performance.now()); };
    stage.addEventListener('pointermove', setPtr);
    stage.addEventListener('pointerdown', setPtr);
    stage.addEventListener('pointerleave', function () { ptr = null; if (still) drawBody(performance.now()); });
  }

  var vis = { hero: true, body: false };
  if (window.IntersectionObserver) {
    var io = new IntersectionObserver(function (es) { es.forEach(function (e) { vis[e.target === thread ? 'hero' : 'body'] = e.isIntersecting; }); });
    if (thread) io.observe(thread); if (bodyCv) io.observe(bodyCv);
  } else vis.body = true;
  function frame(t) {
    if (!document.hidden) { if (vis.hero) drawThread(t); if (vis.body) drawBody(t); }
    if (!still) requestAnimationFrame(frame);
  }
  if (still) { drawThread(0); drawBody(0); window.addEventListener('resize', function () { drawThread(0); drawBody(0); }); }
  else requestAnimationFrame(frame);

  /* ---------- tabs (foundations and existence states) ---------- */
  function tabs(list) {
    var btns = Array.prototype.slice.call(list.querySelectorAll('[role=tab]'));
    function pick(i, focus) {
      btns.forEach(function (b, k) {
        var on = k === i; b.setAttribute('aria-selected', on ? 'true' : 'false'); b.tabIndex = on ? 0 : -1;
        var p = document.getElementById(b.getAttribute('aria-controls')); if (p) p.hidden = !on;
      });
      if (focus) btns[i].focus();
    }
    btns.forEach(function (b, k) {
      b.addEventListener('click', function () { pick(k); });
      b.addEventListener('keydown', function (e) {
        var n = btns.length, j = null;
        if (e.key === 'ArrowRight' || e.key === 'ArrowDown') j = (k + 1) % n;
        else if (e.key === 'ArrowLeft' || e.key === 'ArrowUp') j = (k - 1 + n) % n;
        else if (e.key === 'Home') j = 0; else if (e.key === 'End') j = n - 1;
        if (j !== null) { e.preventDefault(); pick(j, true); }
      });
    });
  }
  Array.prototype.forEach.call(document.querySelectorAll('[role=tablist]'), tabs);

  /* ---------- live Digital World ---------- */
  function esc(s) { return String(s == null ? '' : s).replace(/[&<>"]/g, function (ch) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[ch]; }); }
  var where = {}, names = {}, lastId = 0, shown = 0, MAXROWS = 8, recent = [];
  var feed = document.getElementById('events'), ro = document.getElementById('roster');
  var rtf = window.Intl && Intl.RelativeTimeFormat ? new Intl.RelativeTimeFormat(HZ.lang, { numeric: 'auto' }) : null;
  function ago(at) {
    var s = Math.round(at - Date.now() / 1000);
    if (!rtf) return '';
    if (s > -60) return rtf.format(0, 'second');
    if (s > -3600) return rtf.format(Math.round(s / 60), 'minute');
    if (s > -86400) return rtf.format(Math.round(s / 3600), 'hour');
    return rtf.format(Math.round(s / 86400), 'day');
  }
  function line(e) {
    if (e.kind === 'moved' && HZ.mv && names[e.entity_id] && where[e.location_id]) return HZ.mv.replace('{n}', names[e.entity_id]).replace('{l}', where[e.location_id]);
    return e.text;
  }
  function placeRoster(id, loc) {
    var li = ro && ro.querySelector('li[data-id="' + id + '"] em');
    if (li && where[loc]) li.textContent = HZ.w_at + ' ' + where[loc];
  }
  function paintTimes() {
    if (!feed) return;
    Array.prototype.forEach.call(feed.querySelectorAll('time[data-at]'), function (t) { t.textContent = ago(+t.getAttribute('data-at')); });
  }
  function addEvents(evs, animate) {
    if (!feed || !evs.length) return;
    if (!shown) feed.innerHTML = '';
    evs.forEach(function (e) {
      var li = document.createElement('li');
      if (e.kind === 'moved') li.className = 'mv';
      if (animate && !still) li.className += ' new';
      var dl = e.dialogue ? '<span class="dlg">' + esc(String(e.dialogue).split('\n').slice(0, 2).join(' / ')) + '</span>' : '';
      li.innerHTML = '<span>' + esc(line(e)) + dl + '</span><time data-at="' + (+e.at) + '" datetime="' + new Date(e.at * 1000).toISOString() + '">' + esc(ago(e.at)) + '</time>';
      feed.insertBefore(li, feed.firstChild);
      shown++;
      if (e.kind === 'moved') placeRoster(e.entity_id, e.location_id);
    });
    while (feed.children.length > MAXROWS) feed.removeChild(feed.lastChild);
  }
  function loadWorld() {
    if (!window.fetch) return Promise.resolve();
    return fetch(HZ.api + '/api/public/world', { credentials: 'omit' }).then(function (r) { return r.ok ? r.json() : null; }).then(function (w) {
      if (!w || !w.residents || !w.residents.length) return;
      (w.locations || []).forEach(function (l) { where[l.id] = l.name; });
      w.residents.forEach(function (r) { names[r.id] = r.name; });
      if (ro) ro.innerHTML = w.residents.slice(0, 9).map(function (r) {
        var awake = !r.state || r.state === 'active' || r.state === 'limited';
        return '<li data-id="' + (+r.id) + '"><div style="display:flex;align-items:center;gap:8px"><span class="dot"' + (awake ? '' : ' style="background:#5E5E5B"') + '></span><b>' + esc(r.name) + '</b></div><div><p>' + esc(r.profession || '') + '</p><em>' + esc(HZ.w_at) + ' ' + esc(where[r.location_id] || '') + '</em></div>' +
          '<button type="button" class="btn sec2 talk" data-id="' + (+r.id) + '" data-name="' + esc(r.name) + '" data-prof="' + esc(r.profession || '') + '">' + esc(HZ.chat_btn) + '</button></li>';
      }).join('');
      var dd = document.getElementById('wday'); if (dd && w.day) dd.textContent = '· ' + HZ.w_day + ' ' + w.day;
      recent = w.events || [];
    }).catch(function () { /* keep the server-rendered roster */ });
  }
  // until the live feed answers (older servers have none), show the world's own recent events (newest first there)
  function fallback() {
    if (shown || !recent.length) return;
    addEvents(recent.slice(0, MAXROWS).reverse(), false);
    lastId = Math.max(lastId, recent[0].id || 0);
    paintTimes();
  }
  function live() {
    if (!window.fetch || document.hidden) return;
    fetch(HZ.api + '/api/public/world/live?after=' + lastId, { credentials: 'omit' }).then(function (r) { return r.ok ? r.json() : null; }).then(function (v) {
      if (!v || !v.events) { fallback(); return; }
      var evs = v.events, first = shown === 0;
      if (evs.length) lastId = evs[evs.length - 1].id;
      addEvents(first ? evs.slice(-MAXROWS) : evs, !first);
      paintTimes();
    }).catch(function () { fallback(); });
  }
  loadWorld().then(live);
  setInterval(live, 20000);
  setInterval(paintTimes, 30000);
  document.addEventListener('visibilitychange', function () { if (!document.hidden) live(); });
  if (!still) setInterval(loadWorld, 10 * 60 * 1000);


  /* ---------- chat with a resident ---------- */
  var dlg = document.getElementById('chat'), log = document.getElementById('chat-log'), cform = document.getElementById('chat-form');
  var cin = document.getElementById('chat-in'), cgo = document.getElementById('chat-go'), who = null, opener = null, threads = {};
  function sub(t, n) { return String(t || '').replace('{n}', n); }
  function bubble(cls, text) {
    var li = document.createElement('li'); li.className = cls; li.textContent = text; log.appendChild(li);
    log.scrollTop = log.scrollHeight; return li;
  }
  function openChat(btn) {
    if (!dlg || !dlg.showModal) return;
    who = { id: +btn.getAttribute('data-id'), name: btn.getAttribute('data-name') };
    opener = btn;
    document.getElementById('chat-h').textContent = sub(HZ.chat_title, who.name);
    document.getElementById('chat-prof').textContent = btn.getAttribute('data-prof') || '';
    document.getElementById('chat-note').textContent = sub(HZ.chat_note, who.name);
    cin.placeholder = sub(HZ.chat_ph, who.name);
    log.innerHTML = '';
    (threads[who.id] = threads[who.id] || []).forEach(function (m) { bubble(m.role === 'visitor' ? 'me' : 'them', m.text); });
    dlg.showModal();
    cin.focus();
  }
  if (ro) ro.addEventListener('click', function (e) {
    var b = e.target.closest && e.target.closest('button.talk');
    if (b) openChat(b);
  });
  if (dlg) {
    document.getElementById('chat-x').addEventListener('click', function () { dlg.close(); });
    dlg.addEventListener('click', function (e) { if (e.target === dlg) dlg.close(); });
    dlg.addEventListener('close', function () { if (opener) opener.focus(); });
    cform.addEventListener('submit', function (e) {
      e.preventDefault();
      var text = cin.value.trim();
      if (!text || !who || cgo.disabled) return;
      var th = threads[who.id], id = who.id, name = who.name;
      bubble('me', text);
      var history = th.slice(-6);
      th.push({ role: 'visitor', text: text });
      cin.value = ''; cgo.disabled = true;
      var wait = bubble('them typing', '…');
      fetch(HZ.api + '/api/public/world/chat', { method: 'POST', headers: { 'Content-Type': 'application/json' }, credentials: 'omit',
        body: JSON.stringify({ resident: id, message: text, history: history }) })
        .then(function (r) { return r.json().catch(function () { return {}; }).then(function (j) { return { s: r.status, j: j }; }); })
        .then(function (res) {
          wait.remove();
          if (res.s === 200 && res.j.reply) {
            th.push({ role: 'resident', text: res.j.reply });
            if (typeof res.j.left === 'number') document.getElementById('chat-left').textContent = '· ' + HZ.chat_left.replace('{k}', res.j.left);
            if (who && who.id === id) bubble('them', res.j.reply);
          } else {
            th.pop();
            bubble('sys', res.s === 429 ? HZ.chat_limit : res.s === 503 ? HZ.chat_rest : sub(HZ.chat_err, name));
          }
        })
        .catch(function () { wait.remove(); th.pop(); bubble('sys', sub(HZ.chat_err, name)); })
        .then(function () { cgo.disabled = false; cin.focus(); });
    });
  }

  /* ---------- waitlist ---------- */
  var form = document.getElementById('wl');
  if (!form) return;
  var ok = document.getElementById('wl-ok'), okline = document.getElementById('wl-okline'), err = document.getElementById('wl-err');
  var later = document.getElementById('wl-later'), go = document.getElementById('wl-go'), collab = document.getElementById('wl-collab'), skills = document.getElementById('wl-skills');
  function platName(v) { var n = v; (HZ.platforms || []).forEach(function (p) { if (p[0] === v) n = p[1]; }); return n; }
  function platform() { var c = form.querySelector('input[name=platform]:checked'); return c ? c.value : 'android'; }
  function syncLater() {
    var p = platform();
    if (p === 'android') { later.hidden = true; } else { later.textContent = HZ.later.replace('{p}', platName(p)); later.hidden = false; }
  }
  Array.prototype.forEach.call(form.querySelectorAll('input[name=platform]'), function (r) { r.addEventListener('change', syncLater); });
  collab.addEventListener('change', function () { skills.hidden = !collab.checked; });
  form.addEventListener('input', function (e) { if (e.target.getAttribute('aria-invalid')) { e.target.removeAttribute('aria-invalid'); err.hidden = true; } });
  function fail(msg, field) { err.textContent = msg; err.hidden = false; if (field) { field.setAttribute('aria-invalid', 'true'); field.focus(); } }
  form.addEventListener('submit', function (e) {
    e.preventDefault(); err.hidden = true;
    Array.prototype.forEach.call(form.querySelectorAll('[aria-invalid]'), function (f) { f.removeAttribute('aria-invalid'); });
    var name = form.elements.name.value.trim(), contact = form.elements.contact.value.trim();
    if (!name) return fail(HZ.need_name, form.elements.name);
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(contact) && !/^(@|https?:\/\/t\.me\/)?[A-Za-z][A-Za-z0-9_]{4,31}$/.test(contact)) return fail(HZ.need_contact, form.elements.contact);
    var picked = [];
    if (collab.checked) Array.prototype.forEach.call(form.querySelectorAll('input[name=skills]:checked'), function (c) { picked.push(c.value); });
    var body = {
      name: name, contact: contact, platform: platform(), lang: HZ.lang,
      country: form.elements.country.value.trim(), reason: form.elements.reason.value.trim(),
      collaborate: collab.checked, skills: picked, source: form.elements.source.value,
      website: form.elements.website.value
    };
    go.disabled = true; var label = go.textContent; go.textContent = HZ.f_sending;
    fetch(HZ.api + '/api/public/waitlist', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body), credentials: 'omit' })
      .then(function (r) { return r.json().catch(function () { return {}; }).then(function (j) { return { s: r.status, j: j }; }); })
      .then(function (res) {
        go.disabled = false; go.textContent = label;
        if (res.s === 429) return fail(HZ.err_rate);
        if (res.s >= 400 || !res.j.ok) {
          if (res.j && /contact/i.test(res.j.detail || '')) return fail(HZ.need_contact, form.elements.contact);
          return fail(HZ.err_generic);
        }
        var p = body.platform;
        okline.textContent = res.j.already ? HZ.ok_already : (p === 'android' ? HZ.ok_android : HZ.ok_other.replace('{p}', platName(p)));
        form.hidden = true; ok.hidden = false; ok.focus();
      })
      .catch(function () { go.disabled = false; go.textContent = label; fail(HZ.err_generic); });
  });
  document.getElementById('wl-again').addEventListener('click', function () {
    form.reset(); skills.hidden = true; syncLater(); ok.hidden = true; form.hidden = false; form.elements.name.focus();
  });
})();
