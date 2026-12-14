const native = window.Capacitor?.Plugins?.WorkTimer;
const L = WorkLogic;
const $ = id => document.getElementById(id);
let state = null, hist = null;
let settingsDirty = false;
let lastStateRefresh = 0;
let pendingReset = null;
let view = 'Today';

const fmt = ms => {const s=Math.max(0,Math.floor(ms/1000)),h=Math.floor(s/3600),m=Math.floor(s%3600/60);return `${String(h).padStart(2,'0')}:${String(m).padStart(2,'0')}:${String(s%60).padStart(2,'0')}`};
const clock = ms => new Date(ms).toLocaleTimeString([], {hour:'2-digit',minute:'2-digit'});
const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const sign = ms => Math.round(ms/60000) > 0 ? 'pos' : Math.round(ms/60000) < 0 ? 'neg' : '';
const prettyDay = day => L.parseDay(day).toLocaleDateString('en-US', {weekday:'short', day:'2-digit', month:'short'}).toUpperCase();
const SOURCE = {geofence:'LOC', manual:'MAN', edit:'EDIT'};
const toast = msg => { $('toast').textContent=msg;$('toast').classList.add('show');setTimeout(()=>$('toast').classList.remove('show'),2200) };

async function call(method, options={}) {
  if (!native) throw new Error('Open this project as an Android app');
  return native[method](options);
}

// Runs a native action; shows its error instead of failing silently.
const act = fn => async (...args) => { try { await fn(...args); } catch (e) { toast(e.message || String(e)); } };

async function refresh(full=false) {
  try {
    state = await call('getState'); lastStateRefresh=Date.now();
    if (full || !hist) hist = await call('getHistory');
    render();
  } catch (e) { $('permissionState').textContent=e.message; }
}
const refreshAll = () => refresh(true);

function show(name) {
  view = name;
  for (const v of ['Today','History','Settings']) { $('view'+v).hidden = v !== name; $('tab'+v).className = v === name ? 'on' : ''; }
  render();
}

function renderLocationStatus() {
  const status=$('geofenceStatus');
  if (!state.geoEnabled) {
    status.className='geofence-status off';
    $('geofenceStatusText').textContent='AUTOMATIC LOCATION OFF';
  } else if (!state.fineLocationGranted || !state.backgroundLocationGranted) {
    status.className='geofence-status warning';
    $('geofenceStatusText').textContent='LOCATION PERMISSION NEEDED';
  } else if (!state.geofenceMonitoringActive) {
    status.className='geofence-status warning';
    $('geofenceStatusText').textContent='LOCATION MONITOR STARTING';
  } else if (!state.geofenceStateKnown) {
    status.className='geofence-status warning';
    $('geofenceStatusText').textContent='DETERMINING WORK AREA';
  } else if (state.insideGeofence) {
    status.className='geofence-status inside';
    $('geofenceStatusText').textContent='INSIDE WORK AREA';
  } else {
    status.className='geofence-status outside';
    $('geofenceStatusText').textContent='OUTSIDE WORK AREA';
  }
}

function sessionRows(sessions, activeStart, running) {
  const rows = L.withBreaks(sessions).map(s =>
    (s.breakBefore >= 60000 ? `<div class="break">break ${L.hm(s.breakBefore)}</div>` : '') +
    `<div class="session"><span>${clock(s.start)}</span><span>${clock(s.end)}</span><span><em class="badge">${SOURCE[s.source]||'MAN'}</em>${fmt(s.end-s.start)}</span></div>`);
  if (activeStart != null) {
    const last = sessions.length ? Math.max(...sessions.map(s=>s.end)) : null;
    if (last != null && activeStart - last >= 60000) rows.push(`<div class="break">break ${L.hm(activeStart-last)}</div>`);
    rows.push(`<div class="session active"><span>${clock(activeStart)}</span><span>ACTIVE</span><span><em class="badge">${SOURCE[state.activeSource]||'MAN'}</em>${fmt(running)}</span></div>`);
  }
  return rows.join('');
}

function renderToday(now) {
  const active=state.activeStart!=null;
  const running=active ? now-state.activeStart : 0;
  const total=state.completedMs+running, goal=state.goalMinutes*60000;
  const remaining=Math.max(0,goal-total), pct=goal?Math.min(100,total/goal*100):100;
  $('statusDot').className=active?'active':'';$('statusText').textContent=active?'WORKING':'IDLE';
  $('total').textContent=fmt(total);
  $('elapsed').textContent=fmt(running);$('elapsed').className='num'+(active?' active':'');
  $('since').textContent=active?`since ${clock(state.activeStart)} · ${state.activeSource==='geofence'?'location':'manual'}`:'— timer stopped —';
  if (hist) {
    const closed = L.balance(hist, state.day), todayDiff = total - goal;
    $('balance').textContent = L.signedHm(closed); $('balance').className = 'num ' + sign(closed);
    $('balanceToday').textContent = (goal || total) ? `today ${L.signedHm(todayDiff)}` : '';
  }
  renderLocationStatus();
  $('checkIn').disabled=active;$('checkOut').disabled=!active;
  $('remaining').textContent=fmt(remaining);$('percent').textContent=goal?`${Math.floor(pct)}%`:'DAY OFF';
  $('bar').style.width=`${pct}%`;$('bar').className=pct>=100?'done':'';
  $('eta').textContent=active&&remaining>0?clock(now+remaining):(remaining===0?'✓':'—:—');
  $('goalValue').textContent=L.hm(goal);
  $('goalLabel').textContent='DAILY GOAL';
  $('sessionCount').textContent=state.sessions.length+(active?1:0);
  $('sessions').innerHTML=sessionRows(state.sessions, active?state.activeStart:null, running)||'<p class="empty">NO SESSIONS</p>';
}

function renderHistory(now) {
  if (!hist) return;
  const closed = L.balance(hist, state.day);
  $('histBalance').textContent = L.signedHm(closed); $('histBalance').className = 'hero num ' + sign(closed);
  $('histBalanceNote').textContent = (hist.balanceStart ? `Counted from ${prettyDay(hist.balanceStart)}. ` : '') + 'Closed days only; today is added after midnight.';
  const adjustments = [...(hist.adjustments||[])].sort((a,b)=>b.day.localeCompare(a.day)||b.id-a.id);
  $('adjustList').innerHTML = adjustments.map(a =>
    `<div class="session adj"><span>${prettyDay(a.day)}</span><span>${esc(a.note)||'—'}</span><span class="${sign(a.minutes*60000)}">${L.signedHm(a.minutes*60000)} <button class="x" data-del="${a.id}" aria-label="Delete adjustment">✕</button></span></div>`).join('');

  const todayMs = state.completedMs + (state.activeStart!=null ? now-state.activeStart : 0);
  const today = new Date(now);
  $('weekTotal').textContent = L.hm(L.periodWorked(hist, L.weekStart(today), state.day) - L.worked(hist.days[state.day]?.sessions||[]) + todayMs);
  $('monthTotal').textContent = L.hm(L.periodWorked(hist, L.monthStart(today), state.day) - L.worked(hist.days[state.day]?.sessions||[]) + todayMs);

  const days = Object.keys(hist.days).filter(d => hist.days[d].sessions.length).sort().reverse();
  $('dayCount').textContent = days.length;
  let html = '', month = '';
  for (const day of days) {
    const d = hist.days[day], w = L.worked(d.sessions), diff = w - d.goal*60000;
    if (day.slice(0,7) !== month) {
      month = day.slice(0,7);
      const total = days.filter(x => x.startsWith(month)).reduce((t,x) => t + L.worked(hist.days[x].sessions), 0);
      html += `<div class="month"><span>${L.parseDay(month+'-01').toLocaleDateString('en-US',{month:'long',year:'numeric'}).toUpperCase()}</span><span>${L.hm(total)}</span></div>`;
    }
    html += `<button class="day-row" data-day="${day}"><span>${prettyDay(day)}</span><span>${L.hm(w)}</span><span class="${day===state.day?'':sign(diff)}">${day===state.day?'today':L.signedHm(diff)}</span></button>`;
  }
  $('dayList').innerHTML = html || '<p class="empty">NO HISTORY YET</p>';
}

function renderSettings() {
  if (settingsDirty) return;
  for (let i=0;i<7;i++) $('goalW'+i).value = (state.week?.[i] ?? 0)/60;
  $('breakHours').value = (state.breakMinutes||0)/60;
  $('geoEnabled').checked=state.geoEnabled;$('geoFields').hidden=!state.geoEnabled;
  $('latitude').value=state.latitude||'';$('longitude').value=state.longitude||'';$('radius').value=state.radiusMeters||150;
}

function render() {
  if (!state) return;
  const now=Date.now();
  renderToday(now);
  if (view === 'History') renderHistory(now);
  renderSettings();
  $('permissionState').textContent=state.geoEnabled?(state.fineLocationGranted?(state.backgroundLocationGranted?'Precise and background location are allowed.':'Precise location is allowed. “Allow all the time” is still required.'):'Precise location permission is required.'):'';
}

// ---- sheets (day editor, adjustments, balance) ----
function openSheet(html, onSave) {
  $('sheetBody').innerHTML = html + '<p id="sheetError" class="error"></p><div class="actions"><button id="sheetCancel" class="secondary">CANCEL</button><button id="sheetSave" class="primary">SAVE</button></div>';
  $('sheet').hidden = false;
  $('sheetCancel').onclick = closeSheet;
  $('sheetSave').onclick = async () => {
    try { await onSave(); closeSheet(); await refreshAll(); toast('SAVED'); }
    catch (e) { $('sheetError').textContent = e.message || String(e); }
  };
}
function closeSheet() { $('sheet').hidden = true; $('sheetBody').innerHTML = ''; }

const editRow = (s={}) => `<div class="edit-row" data-source="${esc(s.source||'edit')}" data-start="${s.start??''}" data-end="${s.end??''}"><input type="time" class="t-start" value="${s.start!=null?L.clockOf(s.start):''}" aria-label="Start"><span>–</span><input type="time" class="t-end" value="${s.end!=null?L.clockOf(s.end):''}" aria-label="End"><button class="x" data-remove aria-label="Remove session">✕</button></div>`;

async function openEditor(day) {
  await refreshAll(); // edit the stored day, not a stale copy
  const sessions = day === state.day ? state.sessions : (hist?.days[day]?.sessions || []);
  const activeNote = day === state.day && state.activeStart != null ? `<p class="hint">The active session (since ${clock(state.activeStart)}) keeps running; check out to edit it.</p>` : '';
  openSheet(`<label>EDIT ${prettyDay(day)}</label>${activeNote}<div id="editRows">${sessions.map(editRow).join('')}</div><button id="addRow" class="secondary">+ ADD SESSION</button>`, async () => {
    const orig = v => v === '' ? null : Number(v);
    const rows = [...$('editRows').querySelectorAll('.edit-row')].map(r => ({start:r.querySelector('.t-start').value, end:r.querySelector('.t-end').value, source:r.dataset.source, origStart:orig(r.dataset.start), origEnd:orig(r.dataset.end)}));
    const limit = day === state.day && state.activeStart != null ? state.activeStart : Date.now();
    await call('saveDay', {day, sessions: L.parseSessions(day, rows, limit), checksum: L.checksum(sessions)});
  });
  $('addRow').onclick = () => $('editRows').insertAdjacentHTML('beforeend', editRow());
  $('editRows').onclick = e => { if (e.target.closest('[data-remove]')) e.target.closest('.edit-row').remove(); };
}

function openAdjust() {
  openSheet(`<label>ADD OR DISCOUNT HOURS</label>
    <select id="adjKind"><option value="1">Add overtime (+)</option><option value="-1">Discount time off (−)</option><option value="off">Day off (− that day's goal)</option></select>
    <label for="adjDay">Day</label><input id="adjDay" type="date" value="${state.day}">
    <label for="adjHours">Hours</label><input id="adjHours" type="number" min="0" step="0.25" inputmode="decimal">
    <label for="adjNote">Note</label><input id="adjNote" type="text" maxlength="80" placeholder="e.g. vacation, previous balance">`, async () => {
    const kind = $('adjKind').value, day = $('adjDay').value;
    const hours = Number($('adjHours').value);
    if (!day) throw new Error('Choose a day.');
    if (!(hours > 0)) throw new Error('Enter the hours.');
    const minutes = Math.round(hours*60) * (kind === '1' ? 1 : -1);
    await call('addAdjustment', {day, minutes, note: $('adjNote').value.trim() || (kind === 'off' ? 'Day off' : '')});
  });
  const fillDayOff = () => { if ($('adjKind').value === 'off') $('adjHours').value = (state.week?.[L.parseDay($('adjDay').value || state.day).getDay()] ?? 0)/60; };
  $('adjKind').onchange = fillDayOff; $('adjDay').onchange = fillDayOff;
}

function openSetBalance() {
  const current = hist ? L.balance(hist, state.day) : 0;
  openSheet(`<label>SET BALANCE</label>
    <p class="hint">Your overtime balance before today, in hours. Use a minus sign for a deficit. Earlier days and adjustments stop counting.</p>
    <label for="balHours">Balance (hours)</label><input id="balHours" type="number" step="0.25" inputmode="decimal" value="${(Math.round(current/60000)/60).toFixed(2)}">`, async () => {
    const hours = Number($('balHours').value);
    if (!Number.isFinite(hours) || $('balHours').value === '') throw new Error('Enter the balance in hours.');
    await call('setBalance', {minutes: Math.round(hours*60)});
  });
}

// ---- undo bar ----
function showUndo(text, onUndo, onCommit, ms=5000) {
  $('undoText').textContent = text; $('undo').hidden = false;
  const timer = setTimeout(async () => { $('undo').hidden = true; await onCommit(); }, ms);
  $('undoBtn').onclick = () => { clearTimeout(timer); $('undo').hidden = true; onUndo(); };
}

// ---- wiring ----
$('tabToday').onclick=()=>show('Today');
$('tabHistory').onclick=()=>{show('History');refreshAll()};
$('tabSettings').onclick=()=>show('Settings');
$('checkIn').onclick=act(async()=>{await call('startManual');await refresh();toast('CHECKED IN')});
$('checkOut').onclick=act(async()=>{await call('stopManual');await refreshAll();toast(state?.insideGeofence?'PAUSED · LOCATION DISABLED UNTIL EXIT':'CHECKED OUT')});
$('editToday').onclick=()=>openEditor(state.day);
$('addAdjust').onclick=openAdjust;
$('setBalance').onclick=openSetBalance;
$('addDay').onclick=()=>{const d=$('addDayDate').value;if(!d)return toast('CHOOSE A DAY');if(d>state.day)return toast('FUTURE DAYS CANNOT BE EDITED');openEditor(d)};
$('dayList').onclick=e=>{const row=e.target.closest('[data-day]');if(row)openEditor(row.dataset.day)};
$('adjustList').onclick=act(async e=>{const b=e.target.closest('[data-del]');if(!b)return;await call('deleteAdjustment',{id:Number(b.dataset.del)});await refreshAll();toast('ADJUSTMENT DELETED')});
$('exportCsv').onclick=act(async()=>{await refreshAll();await call('shareFile',{filename:`work-timer-${state.day}.csv`,content:L.csv(hist),mimeType:'text/csv'})});

$('geoEnabled').onchange=async()=>{settingsDirty=true;$('geoFields').hidden=!$('geoEnabled').checked;if($('geoEnabled').checked){try{const result=await call('requestPermissions',{location:true});if(result?.next)toast(result.next)}catch(e){toast(e.message)}}};
$('viewSettings').oninput=()=>{settingsDirty=true};
$('useLocation').onclick=async()=>{try{const p=await call('getCurrentLocation');$('latitude').value=p.latitude;$('longitude').value=p.longitude;settingsDirty=true;toast('LOCATION CAPTURED')}catch(e){toast(e.message)}};
$('permissions').onclick=async()=>{try{const result=await call('requestPermissions',{location:$('geoEnabled').checked});if(result?.next)toast(result.next);await refresh()}catch(e){toast(e.message)}};
$('saveSettings').onclick=async()=>{try{
  const week=[0,1,2,3,4,5,6].map(i=>Math.round(Number($('goalW'+i).value||0)*60));
  await call('configure',{week,breakMinutes:Math.round(Number($('breakHours').value||0)*60),geoEnabled:$('geoEnabled').checked,latitude:Number($('latitude').value),longitude:Number($('longitude').value),radiusMeters:Number($('radius').value)});
  settingsDirty=false;await refreshAll();toast('SETTINGS SAVED')}catch(e){toast(e.message)}};
$('resetDay').onclick=()=>{
  if(pendingReset)return;
  pendingReset=true;
  showUndo('TODAY WILL BE RESET', ()=>{pendingReset=null;toast('RESET CANCELLED')}, act(async()=>{pendingReset=null;await call('resetDay');await refreshAll();toast('DAY RESET')}));
};

document.addEventListener?.('visibilitychange',()=>{if(!document.hidden)refreshAll()});
setInterval(()=>{const d=new Date();$('date').innerHTML=d.toLocaleDateString('en-US', {weekday:'short',day:'2-digit',month:'short',year:'numeric'}).toUpperCase()+`<br>${d.toLocaleTimeString('en-US')}`;if(!state||Date.now()-lastStateRefresh>=15000)refresh(state&&state.day!==L.dayKey(d));else render()},1000);
refreshAll();
