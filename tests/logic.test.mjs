import test from 'node:test';
import assert from 'node:assert/strict';
import L from '../web/logic.js';

const at = (d, h, m) => new Date(`${d}T${String(h).padStart(2,'0')}:${String(m).padStart(2,'0')}`).getTime();
const s = (d, h1, m1, h2, m2, source='manual') => ({start: at(d,h1,m1), end: at(d,h2,m2), source});

test('balance counts closed worked days, adjustments and a reset base', () => {
  const h = {days: {
    '2026-12-10': {goal: 480, sessions: [s('2026-12-10',8,0,12,0), s('2026-12-10',13,0,18,0)]}, // +1:00
    '2026-12-11': {goal: 480, sessions: [s('2026-12-11',9,0,16,0)]},                           // -1:00
    '2026-12-13': {goal: 0,   sessions: [s('2026-12-13',10,0,12,30)]},                         // weekend +2:30
    '2026-12-12': {goal: 480, sessions: []},                                                    // nothing logged: ignored
    '2026-12-14': {goal: 480, sessions: [s('2026-12-14',8,0,9,0)]},                            // today: not closed
  }, adjustments: [{id: 1, day: '2026-12-12', minutes: -480, note: 'Day off'}]};
  assert.equal(L.signedHm(L.balance(h, '2026-12-14')), '-5:30');
  // Set balance to +10:00 at the start of today: only later days and later adjustments count.
  const set = {...h, balanceBase: 600, balanceStart: '2026-12-14', balanceSetAt: 1000};
  assert.equal(L.signedHm(L.balance(set, '2026-12-14')), '+10:00');
  set.adjustments = [...h.adjustments, {id: 2000, day: '2026-12-14', minutes: -480, note: 'Day off'}];
  assert.equal(L.signedHm(L.balance(set, '2026-12-14')), '+2:00');
});

test('signed hours format', () => {
  assert.equal(L.signedHm(0), '0:00');
  assert.equal(L.signedHm(-30 * 60000), '-0:30');
  assert.equal(L.signedHm(125 * 60000), '+2:05');
  assert.equal(L.signedHm(-20000), '0:00');
});

test('parseSessions sorts, accepts midnight end and rejects overlaps and future ends', () => {
  const out = L.parseSessions('2026-12-10', [{start: '13:00', end: '00:00'}, {start: '08:00', end: '12:00', source: 'geofence'}], Infinity);
  assert.deepEqual(out.map(x => x.source), ['geofence', 'edit']);
  assert.equal(out[1].end, new Date(2026, 11, 11).getTime());
  assert.throws(() => L.parseSessions('2026-12-10', [{start: '08:00', end: '12:00'}, {start: '11:00', end: '13:00'}], Infinity), /overlap/);
  assert.throws(() => L.parseSessions('2026-12-10', [{start: '12:00', end: '08:00'}], Infinity), /after start/);
  assert.throws(() => L.parseSessions('2026-12-10', [{start: '08:00', end: '12:00'}], at('2026-12-10',10,0)), /future/);
  assert.throws(() => L.parseSessions('2026-12-10', [{start: '', end: '12:00'}], Infinity), /Fill in/);
});

test('withBreaks and period totals', () => {
  const rows = L.withBreaks([s('2026-12-10',13,0,17,0), s('2026-12-10',8,0,12,0)]);
  assert.equal(rows[1].breakBefore, 3600000);
  const h = {days: {'2026-12-08': {goal: 480, sessions: [s('2026-12-08',8,0,10,0)]}, '2026-12-14': {goal: 480, sessions: [s('2026-12-14',8,0,9,0)]}}};
  assert.equal(L.weekStart(new Date(2026, 11, 14)), '2026-12-14'); // Monday
  assert.equal(L.weekStart(new Date(2026, 11, 13)), '2026-12-07'); // Sunday belongs to the previous week
  assert.equal(L.hm(L.periodWorked(h, '2026-12-01', '2026-12-14')), '3:00');
});

test('csv escapes notes and includes sessions and adjustments', () => {
  const text = L.csv({days: {'2026-12-10': {goal: 480, sessions: [s('2026-12-10',8,0,12,30)]}}, adjustments: [{id: 1, day: '2026-12-11', minutes: -480, note: 'Day off, "flex"'}]});
  const lines = text.trim().split('\n');
  assert.equal(lines[0], 'date,type,start,end,hours,note');
  assert.equal(lines[1], '2026-12-10,session,08:00,12:30,4.50,manual');
  assert.equal(lines[2], '2026-12-11,adjustment,,,-8.00,"Day off, ""flex"""');
});

test('unchanged editor times keep their original timestamps', () => {
  const orig = {start: at('2026-12-10',8,0) + 30500, end: at('2026-12-10',8,0) + 45000};
  const [out] = L.parseSessions('2026-12-10', [{start: '08:00', end: '08:00', origStart: orig.start, origEnd: orig.end}], Infinity);
  assert.deepEqual([out.start, out.end], [orig.start, orig.end]);
  const [moved] = L.parseSessions('2026-12-10', [{start: '07:00', end: '08:00', origStart: orig.start, origEnd: orig.end}], Infinity);
  assert.equal(moved.start, at('2026-12-10',7,0));
  assert.equal(moved.end, orig.end);
  assert.equal(L.checksum([orig]), 1 + orig.start * 3 + orig.end);
});
