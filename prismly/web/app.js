'use strict';
/* Prismly admin UI. Every dynamic value is inserted as plain text nodes; no HTML parsing APIs are used. */

const state = { csrf: null, user: null, tab: 'links', q: '', page: 1, size: 8 };
const root = document.getElementById('app');
const nf = new Intl.NumberFormat();

function h(tag, props, ...kids) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (v === null || v === undefined || v === false) continue;
    if (k === 'class') el.className = v;
    else if (k === 'text') el.textContent = v;
    else if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
    else if (k === 'value' || k === 'disabled' || k === 'required' || k === 'checked') el[k] = v;
    else el.setAttribute(k, v === true ? '' : v);
  }
  for (const kid of kids.flat()) {
    if (kid === null || kid === undefined || kid === false) continue;
    el.append(kid.nodeType ? kid : document.createTextNode(String(kid)));
  }
  return el;
}

function svg(tag, attrs, ...kids) {
  const el = document.createElementNS('http://www.w3.org/2000/svg', tag);
  for (const [k, v] of Object.entries(attrs || {})) el.setAttribute(k, v);
  kids.forEach(k => el.append(k));
  return el;
}

function toast(msg, kind) {
  const t = h('div', { class: 'toast ' + (kind || 'ok'), text: msg });
  document.getElementById('toasts').append(t);
  setTimeout(() => t.remove(), 4500);
}

async function api(path, opts) {
  const o = opts || {};
  const init = { method: o.method || 'GET', headers: {}, credentials: 'same-origin' };
  if (o.body !== undefined) { init.headers['Content-Type'] = 'application/json'; init.body = JSON.stringify(o.body); }
  if (init.method !== 'GET' && state.csrf) init.headers['X-CSRF-Token'] = state.csrf;
  const r = await fetch(path, init);
  let data = null;
  if (r.status !== 204 && (r.headers.get('content-type') || '').includes('json')) data = await r.json();
  if (!r.ok) {
    if (r.status === 401 && state.user) { state.user = null; state.csrf = null; render(); toast('Your session ended. Sign in again.', 'bad'); }
    const e = new Error((data && data.message) || ('Request failed (' + r.status + ')'));
    e.status = r.status;
    throw e;
  }
  return data;
}

function ask(title, text, okLabel) {
  return new Promise(resolve => {
    const d = document.getElementById('dlg');
    d.returnValue = '';
    d.replaceChildren(
      h('h2', { text: title }), h('p', { class: 'muted', text }),
      h('div', { class: 'row end' },
        h('button', { class: 'btn ghost', type: 'button', text: 'Cancel', onclick: () => d.close('cancel') }),
        h('button', { class: 'btn danger', type: 'button', text: okLabel, onclick: () => d.close('ok') })));
    d.onclose = () => resolve(d.returnValue === 'ok');
    d.showModal();
  });
}

const field = (label, input) => h('label', { class: 'field' }, h('span', { text: label }), input);
const brand = () => h('div', { class: 'brand' }, h('img', { src: '/favicon.svg', alt: '', width: '30', height: '30' }), h('span', { text: 'Prismly' }));
const when = iso => iso ? new Date(iso).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' }) : '';

/* ---------- sign in ---------- */
function viewLogin() {
  const err = h('p', { class: 'error', role: 'alert' });
  const u = h('input', { id: 'u', name: 'username', autocomplete: 'username', required: true, maxlength: '32' });
  const p = h('input', { id: 'p', name: 'password', type: 'password', autocomplete: 'current-password', required: true, maxlength: '128' });
  const btn = h('button', { class: 'btn primary', type: 'submit', text: 'Sign in' });
  const form = h('form', {
    class: 'stack',
    onsubmit: async e => {
      e.preventDefault();
      err.textContent = '';
      btn.disabled = true;
      try {
        const r = await api('/api/login', { method: 'POST', body: { username: u.value, password: p.value } });
        state.user = r.username; state.csrf = r.csrfToken; state.tab = 'links';
        render();
      } catch (x) { err.textContent = x.message; p.value = ''; p.focus(); }
      finally { btn.disabled = false; }
    }
  }, field('Username', u), field('Password', p), err, btn);
  return h('main', { class: 'login' },
    h('section', { class: 'glass login-card' }, brand(), h('h1', { text: 'Welcome back' }),
      h('p', { class: 'muted', text: 'Sign in to shape short links, set expiry rules and watch the clicks roll in.' }), form));
}

/* ---------- shell ---------- */
function render() {
  if (!state.user) { root.replaceChildren(viewLogin()); return; }
  const body = h('div', { id: 'view' });
  const tabs = [['links', 'Links'], ['overview', 'Overview'], ['account', 'Account']];
  const bar = h('header', { class: 'glass topbar' }, brand(),
    h('nav', { class: 'tabs', 'aria-label': 'Sections' },
      tabs.map(([k, t]) => h('button', { class: 'tab' + (state.tab === k ? ' on' : ''), type: 'button',
        'aria-current': state.tab === k ? 'page' : null, text: t, onclick: () => { state.tab = k; render(); } }))),
    h('span', { class: 'grow' }), h('span', { class: 'muted who', text: state.user }),
    h('button', { class: 'btn ghost', type: 'button', text: 'Sign out', onclick: signOut }));
  root.replaceChildren(h('div', { class: 'wrap' }, bar, body));
  ({ links: viewLinks, overview: viewOverview, account: viewAccount })[state.tab](body);
}

async function signOut() {
  try { await api('/api/logout', { method: 'POST' }); } catch (e) { /* already signed out */ }
  state.user = null; state.csrf = null;
  render();
}

/* ---------- links ---------- */
function viewLinks(body) {
  const url = h('input', { name: 'url', type: 'url', required: true, maxlength: '2048', autocomplete: 'off', placeholder: 'https://example.com/a/very/long/page' });
  const alias = h('input', { name: 'alias', maxlength: '32', autocomplete: 'off', pattern: '[A-Za-z0-9_\\-]{3,32}', placeholder: 'summer-sale' });
  const title = h('input', { name: 'title', maxlength: '200', autocomplete: 'off', placeholder: 'Spring campaign banner' });
  const exp = h('input', { name: 'expires', type: 'datetime-local' });
  const max = h('input', { name: 'max', type: 'number', min: '1', step: '1', placeholder: 'No limit' });
  const err = h('p', { class: 'error', role: 'alert' });
  const submit = h('button', { class: 'btn primary', type: 'submit', text: 'Create short link' });
  const results = h('div', { 'aria-live': 'polite' });

  const form = h('form', {
    class: 'create',
    onsubmit: async e => {
      e.preventDefault();
      err.textContent = '';
      const b = { url: url.value.trim() };
      if (alias.value.trim()) b.alias = alias.value.trim();
      if (title.value.trim()) b.title = title.value.trim();
      if (exp.value) b.expiresAt = new Date(exp.value).toISOString();
      if (max.value) b.maxClicks = parseInt(max.value, 10);
      submit.disabled = true;
      try {
        const l = await api('/api/links', { method: 'POST', body: b });
        form.reset();
        state.page = 1; state.q = '';
        try { await navigator.clipboard.writeText(l.shortUrl); toast('Created and copied ' + l.shortUrl); }
        catch (x) { toast('Created ' + l.shortUrl); }
        load(results);
      } catch (x) { err.textContent = x.message; }
      finally { submit.disabled = false; }
    }
  },
  h('div', { class: 'wide' }, h('h2', { text: 'New short link' })),
  field('Destination URL', url), field('Custom alias (optional)', alias),
  h('div', { class: 'wide' }, field('Title (optional)', title)),
  h('div', { class: 'three' }, field('Expires at (optional)', exp), field('Click limit (optional)', max),
    h('div', { class: 'row', style: null }, submit)),
  h('div', { class: 'wide' }, err));

  const search = h('input', { type: 'search', placeholder: 'Search by code, title or destination', 'aria-label': 'Search links', value: state.q });
  let timer;
  search.addEventListener('input', () => { clearTimeout(timer); timer = setTimeout(() => { state.q = search.value.trim(); state.page = 1; load(results); }, 250); });
  const purge = h('button', { class: 'btn ghost', type: 'button', text: 'Remove expired', onclick: async () => {
    if (!await ask('Remove expired links?', 'Every link past its expiry time is deleted permanently, with its analytics.', 'Remove')) return;
    try { const r = await api('/api/links/purge-expired', { method: 'POST' }); toast(r.removed + ' expired link(s) removed'); load(results); }
    catch (x) { toast(x.message, 'bad'); }
  } });
  const exp2 = h('a', { class: 'btn ghost', href: '/api/links/export.csv', download: 'prismly-links.csv', text: 'Export CSV' });

  body.replaceChildren(
    h('section', { class: 'glass card' }, form),
    h('section', { class: 'glass card' }, h('div', { class: 'toolbar' }, h('h2', { text: 'Your links' }), h('span', { class: 'grow' }), search, purge, exp2), results));
  load(results);
}

async function load(box) {
  try {
    const d = await api('/api/links?q=' + encodeURIComponent(state.q) + '&page=' + state.page + '&size=' + state.size);
    const pages = Math.max(1, Math.ceil(d.total / d.size));
    if (state.page > pages) { state.page = pages; return load(box); }
    if (!d.items.length) {
      box.replaceChildren(h('div', { class: 'empty', text: state.q ? 'No links match your search.' : 'No links yet. Paste a URL above to create your first one.' }));
      return;
    }
    const table = h('table', { class: 'tbl' },
      h('thead', {}, h('tr', {}, ['Short link', 'Destination', 'Clicks', 'Status', 'Actions'].map(t => h('th', { text: t })))),
      h('tbody', {}, d.items.map(l => row(l, box))));
    const pager = h('div', { class: 'pager' },
      h('button', { class: 'btn ghost', type: 'button', text: 'Previous', disabled: state.page <= 1, onclick: () => { state.page--; load(box); } }),
      h('span', { class: 'muted', text: 'Page ' + state.page + ' of ' + pages + ' (' + nf.format(d.total) + ' links)' }),
      h('button', { class: 'btn ghost', type: 'button', text: 'Next', disabled: state.page >= pages, onclick: () => { state.page++; load(box); } }));
    box.replaceChildren(table, pager);
  } catch (x) { toast(x.message, 'bad'); }
}

function row(l, box) {
  const td = (label, ...k) => h('td', { 'data-label': label }, k);
  const copy = h('button', { class: 'icon', type: 'button', 'aria-label': 'Copy short link ' + l.code, text: 'Copy', onclick: async () => {
    try { await navigator.clipboard.writeText(l.shortUrl); toast('Copied ' + l.shortUrl); } catch (e) { toast('Copy failed. Select the link and copy it manually.', 'bad'); }
  } });
  const toggle = h('button', { class: 'icon', type: 'button', text: l.enabled ? 'Pause' : 'Resume', onclick: async () => {
    try { await api('/api/links/' + encodeURIComponent(l.code), { method: 'PATCH', body: { enabled: !l.enabled } }); load(box); }
    catch (x) { toast(x.message, 'bad'); }
  } });
  const del = h('button', { class: 'icon warn', type: 'button', text: 'Delete', onclick: async () => {
    if (!await ask('Delete /' + l.code + '?', 'The short link stops working immediately and its analytics are removed.', 'Delete link')) return;
    try { await api('/api/links/' + encodeURIComponent(l.code), { method: 'DELETE' }); toast('Deleted /' + l.code); load(box); }
    catch (x) { toast(x.message, 'bad'); }
  } });
  return h('tr', {},
    td('Short link', h('div', { class: 'short' }, h('a', { href: l.shortUrl, target: '_blank', rel: 'noopener noreferrer', text: l.shortUrl.replace(/^https?:\/\//, '') }), copy),
      l.title ? h('div', { class: 'muted small', text: l.title }) : null,
      l.expiresAt ? h('div', { class: 'muted small', text: 'Expires ' + when(l.expiresAt) }) : null),
    td('Destination', h('span', { class: 'dest', title: l.target, text: l.target })),
    td('Clicks', nf.format(l.clicks) + (l.maxClicks ? ' of ' + nf.format(l.maxClicks) : '')),
    td('Status', h('span', { class: 'pill ' + l.status, text: l.status })),
    td('Actions', h('div', { class: 'acts' }, h('button', { class: 'icon', type: 'button', text: 'Stats', onclick: () => showStats(l) }), toggle, del)));
}

/* ---------- analytics ---------- */
function chart(series) {
  const W = 640, H = 170, pad = 22, n = series.length;
  const max = Math.max(1, ...series.map(s => s.count));
  const bw = (W - pad * 2) / n;
  const s = svg('svg', { viewBox: '0 0 ' + W + ' ' + H, class: 'chart', role: 'img', 'aria-label': 'Clicks per day' });
  const grad = svg('linearGradient', { id: 'prismbar', x1: '0', y1: '0', x2: '0', y2: '1' },
    svg('stop', { offset: '0', 'stop-color': '#00f0ff' }), svg('stop', { offset: '0.55', 'stop-color': '#8a5cff' }), svg('stop', { offset: '1', 'stop-color': '#ff3d9a' }));
  s.append(svg('defs', {}, grad));
  series.forEach((p, i) => {
    const bh = p.count ? Math.max(5, (H - pad * 2) * p.count / max) : 2;
    const r = svg('rect', { x: pad + i * bw + bw * 0.18, y: H - pad - bh, width: bw * 0.64, height: bh, rx: 3, class: 'col' + (p.count ? '' : ' zero') });
    r.append(svg('title', {}, p.date + ': ' + p.count + (p.count === 1 ? ' click' : ' clicks')));
    s.append(r);
  });
  s.append(svg('text', { x: pad, y: H - 5, class: 'axis' }, series[0].date), svg('text', { x: W - pad, y: H - 5, class: 'axis', 'text-anchor': 'end' }, series[n - 1].date));
  return s;
}

function meters(title, items) {
  const total = items.reduce((a, b) => a + b.count, 0) || 1;
  const box = h('div', {}, h('h3', { text: title }));
  if (!items.length) box.append(h('p', { class: 'muted small', text: 'No data yet.' }));
  items.slice(0, 6).forEach(it => {
    const bar = h('i', {});
    bar.style.width = Math.max(2, Math.round(it.count * 100 / total)) + '%';
    box.append(h('div', { class: 'meter' }, h('div', {}, h('span', { text: it.name }), h('span', { class: 'muted', text: nf.format(it.count) })), bar));
  });
  return box;
}

async function showStats(l) {
  try {
    const d = await api('/api/links/' + encodeURIComponent(l.code) + '/stats');
    const dlg = document.getElementById('dlg');
    dlg.returnValue = '';
    dlg.onclose = null;
    dlg.replaceChildren(
      h('div', { class: 'row between' }, h('h2', { text: 'Stats for /' + l.code }),
        h('button', { class: 'icon', type: 'button', text: 'Close', onclick: () => dlg.close() })),
      h('p', { class: 'muted', text: nf.format(d.clicks) + ' total clicks. The chart shows the last 30 days (UTC).' }),
      chart(d.daily),
      h('div', { class: 'break' }, meters('Browsers', d.browsers), meters('Operating systems', d.os), meters('Devices', d.devices), meters('Referrers', d.referrers)));
    dlg.showModal();
  } catch (x) { toast(x.message, 'bad'); }
}

async function viewOverview(body) {
  try {
    const d = await api('/api/overview');
    const tile = (n, label) => h('div', { class: 'glass tile' }, h('b', { text: nf.format(n) }), h('span', { text: label }));
    body.replaceChildren(
      h('div', { class: 'tiles' }, tile(d.totalLinks, 'Links'), tile(d.activeLinks, 'Active now'), tile(d.totalClicks, 'Total clicks'), tile(d.clicksToday, 'Clicks today')),
      h('div', { class: 'two' },
        h('section', { class: 'glass card' }, h('h2', { text: 'Clicks, last 14 days' }), chart(d.daily)),
        h('section', { class: 'glass card' }, h('h2', { text: 'Most clicked' }),
          d.topLinks.length ? h('ul', { class: 'toplist' }, d.topLinks.map(t => h('li', {}, h('span', { text: '/' + t.code + (t.title ? '  ' + t.title : '') }), h('b', { text: nf.format(t.clicks) }))))
            : h('p', { class: 'muted', text: 'Create a link to see it ranked here.' }))));
  } catch (x) { toast(x.message, 'bad'); }
}

/* ---------- account ---------- */
function viewAccount(body) {
  const cur = h('input', { type: 'password', autocomplete: 'current-password', required: true, maxlength: '128' });
  const nw = h('input', { type: 'password', autocomplete: 'new-password', required: true, minlength: '12', maxlength: '128' });
  const again = h('input', { type: 'password', autocomplete: 'new-password', required: true, minlength: '12', maxlength: '128' });
  const err = h('p', { class: 'error', role: 'alert' });
  const btn = h('button', { class: 'btn primary', type: 'submit', text: 'Change password' });
  const form = h('form', { class: 'stack', onsubmit: async e => {
    e.preventDefault();
    err.textContent = '';
    if (nw.value !== again.value) { err.textContent = 'The new passwords do not match.'; return; }
    btn.disabled = true;
    try {
      const r = await api('/api/password', { method: 'POST', body: { currentPassword: cur.value, newPassword: nw.value } });
      state.csrf = r.csrfToken;
      form.reset();
      toast('Password changed. Other sessions were signed out.');
    } catch (x) { err.textContent = x.message; }
    finally { btn.disabled = false; }
  } }, field('Current password', cur), field('New password (12+ characters, mixed types)', nw), field('Repeat new password', again), err, btn);
  body.replaceChildren(h('section', { class: 'glass card stack', style: null },
    h('h2', { text: 'Account' }), h('p', { class: 'muted', text: 'Signed in as ' + state.user + '. Changing the password signs out every other session.' }), form));
}

/* ---------- glass sheen follows the pointer ---------- */
document.addEventListener('pointermove', e => {
  const g = e.target.closest ? e.target.closest('.glass') : null;
  if (!g) return;
  const r = g.getBoundingClientRect();
  g.style.setProperty('--mx', (e.clientX - r.left) + 'px');
  g.style.setProperty('--my', (e.clientY - r.top) + 'px');
}, { passive: true });

(async function init() {
  try {
    const s = await api('/api/session');
    if (s.authenticated) { state.user = s.username; state.csrf = s.csrfToken; }
  } catch (e) { /* show sign-in */ }
  render();
})();
