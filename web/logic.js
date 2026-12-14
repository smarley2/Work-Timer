// Pure calculations shared by the UI and the Node tests. No DOM access here.
var WorkLogic = (() => {
  const MIN = 60000;
  const pad = n => String(n).padStart(2, '0');
  const dayKey = d => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
  const parseDay = day => new Date(`${day}T00:00`);
  const worked = sessions => sessions.reduce((t, s) => t + Math.max(0, s.end - s.start), 0);
  const hm = ms => { const m = Math.round(Math.abs(ms) / MIN); return `${ms < 0 && m ? '-' : ''}${Math.floor(m / 60)}:${pad(m % 60)}`; };
  const signedHm = ms => (Math.round(ms / MIN) > 0 ? '+' : '') + hm(ms);
  const clockOf = ms => { const d = new Date(ms); return `${pad(d.getHours())}:${pad(d.getMinutes())}`; };
  const inBalance = (h, day) => !h.balanceStart || day >= h.balanceStart;
  // After "set balance", only adjustments created later count (id = creation time).
  const adjustmentCounts = (h, a) => !h.balanceSetAt || a.id > h.balanceSetAt;

  // Overtime balance of closed days (before today), in ms. Only days with recorded work count;
  // a day off is entered as a negative adjustment.
  function balance(h, today) {
    let total = (h.balanceBase || 0) * MIN;
    for (const a of h.adjustments || []) if (adjustmentCounts(h, a)) total += a.minutes * MIN;
    for (const [day, d] of Object.entries(h.days || {})) {
      if (day < today && inBalance(h, day) && d.sessions.length) total += worked(d.sessions) - d.goal * MIN;
    }
    return total;
  }

  // Worked ms between two day keys, inclusive.
  function periodWorked(h, from, to) {
    let total = 0;
    for (const [day, d] of Object.entries(h.days || {})) if (day >= from && day <= to) total += worked(d.sessions);
    return total;
  }

  function weekStart(date) { const d = new Date(date); d.setDate(d.getDate() - (d.getDay() + 6) % 7); return dayKey(d); }
  const monthStart = date => dayKey(new Date(date.getFullYear(), date.getMonth(), 1));

  // Sessions sorted by start with the pause before each one.
  function withBreaks(sessions) {
    const sorted = [...sessions].sort((a, b) => a.start - b.start);
    return sorted.map((s, i) => ({ ...s, breakBefore: i ? Math.max(0, s.start - sorted[i - 1].end) : 0 }));
  }

  // Must match WorkTimerState.checksum: detects a day that changed while the editor was open.
  const checksum = sessions => sessions.reduce((t, s) => t + s.start * 3 + s.end, sessions.length);

  // Converts editor rows {start:'08:00', end:'12:00', source, origStart, origEnd} into validated sessions of one day.
  // An unchanged time keeps its original timestamp, so seconds and DST-ambiguous times survive a save.
  // `limit` is the latest allowed end (now, or the start of the active session).
  function parseSessions(day, rows, limit) {
    const base = parseDay(day);
    const next = new Date(base); next.setDate(next.getDate() + 1);
    const at = t => { const [h, m] = t.split(':').map(Number); const d = new Date(base); d.setHours(h, m, 0, 0); return d.getTime(); };
    const out = rows.map(r => {
      if (!r.start || !r.end) throw new Error('Fill in start and end times.');
      const start = r.origStart != null && r.start === clockOf(r.origStart) ? r.origStart : at(r.start);
      const end = r.origEnd != null && r.end === clockOf(r.origEnd) ? r.origEnd : r.end === '00:00' ? next.getTime() : at(r.end);
      if (!(end > start)) throw new Error(`End must be after start (${r.start}–${r.end}).`);
      return { start, end, source: r.source || 'edit' };
    }).sort((a, b) => a.start - b.start);
    for (let i = 1; i < out.length; i++) if (out[i].start < out[i - 1].end) throw new Error('Sessions overlap.');
    if (out.length && out[out.length - 1].end > limit) throw new Error('Sessions cannot end in the future or after the active session started.');
    return out;
  }

  function csv(h) {
    const q = v => { v = String(v ?? ''); return /[",\n]/.test(v) ? `"${v.replace(/"/g, '""')}"` : v; };
    const hours = ms => (ms / 3600000).toFixed(2);
    const rows = [['date', 'type', 'start', 'end', 'hours', 'note']];
    for (const day of Object.keys(h.days || {}).sort()) {
      for (const s of withBreaks(h.days[day].sessions)) rows.push([day, 'session', clockOf(s.start), clockOf(s.end), hours(s.end - s.start), s.source || '']);
    }
    for (const a of [...(h.adjustments || [])].sort((x, y) => x.day.localeCompare(y.day))) rows.push([a.day, 'adjustment', '', '', hours(a.minutes * MIN), a.note]);
    if (h.balanceStart) rows.push([h.balanceStart, 'balance set', '', '', hours((h.balanceBase || 0) * MIN), 'balance before this day']);
    return rows.map(r => r.map(q).join(',')).join('\n') + '\n';
  }

  return { checksum, dayKey, parseDay, worked, hm, signedHm, clockOf, balance, periodWorked, weekStart, monthStart, withBreaks, parseSessions, csv };
})();
if (typeof module !== 'undefined') module.exports = WorkLogic;
