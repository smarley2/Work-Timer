import test from 'node:test';
import assert from 'node:assert/strict';
import vm from 'node:vm';
import { readFile } from 'node:fs/promises';

class Element {
  constructor() { this.hidden=false; this.checked=false; this.disabled=false; this.value=''; this.textContent=''; this.innerHTML=''; this.className=''; this.style={}; this.classList={add(){},remove(){}}; }
}

async function loadApp(stateOverrides={}, historyOverrides={}) {
  const elements={};
  const get=id=>elements[id]??=new Element();
  get('settingsBody').hidden=true; get('geoFields').hidden=true;
  let interval;
  let permissionCalls=0;
  const calls=[];
  const currentState={day:'2026-12-14',activeStart:null,completedMs:0,goalMinutes:480,week:[0,480,480,480,480,480,0],breakMinutes:0,sessions:[],geoEnabled:false,latitude:0,longitude:0,radiusMeters:150,insideGeofence:false,fineLocationGranted:false,backgroundLocationGranted:false,geofenceMonitoringActive:false,geofenceStateKnown:false,...stateOverrides};
  const history={days:{},adjustments:[],balanceBase:0,balanceStart:'',week:currentState.week,...historyOverrides};
  const native={
    async getState(){return currentState},
    async getHistory(){return history},
    async requestPermissions(o){permissionCalls++;calls.push(['requestPermissions',o]);return {next:'Select precise location.'}},
    async getCurrentLocation(){return {latitude:47.17,longitude:9.47}},
    async configure(o){calls.push(['configure',o])},async startManual(){},async stopManual(){},async resetDay(){calls.push(['resetDay'])}
  };
  const document={getElementById:get,addEventListener(){},hidden:false};
  const timers=[];
  const context={window:{Capacitor:{Plugins:{WorkTimer:native}}},document,setInterval:fn=>{interval=fn},setTimeout:fn=>{timers.push(fn);return timers.length},clearTimeout:id=>{timers[id-1]=null},confirm:()=>true,Date,Number,Math,console,Object,String};
  vm.createContext(context);
  vm.runInContext(await readFile(new URL('../web/logic.js',import.meta.url),'utf8'),context);
  vm.runInContext(await readFile(new URL('../web/app.js',import.meta.url),'utf8'),context);
  await new Promise(resolve=>setImmediate(resolve));
  return {elements,get,currentState,calls,timers,runInterval:()=>interval(),permissionCalls:()=>permissionCalls};
}

test('geofence form stays open and current-location button fills coordinates', async () => {
  const {elements,runInterval,permissionCalls,calls}=await loadApp();

  elements.geoEnabled.checked=true;
  await elements.geoEnabled.onchange();
  assert.equal(elements.geoFields.hidden,false);
  assert.equal(permissionCalls(),1);
  assert.equal(calls[0][1].location,true);

  runInterval();
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(elements.geoFields.hidden,false,'periodic rendering must not discard unsaved settings');

  await elements.useLocation.onclick();
  assert.equal(elements.latitude.value,47.17);
  assert.equal(elements.longitude.value,9.47);
});

test('location indicator distinguishes unknown, inside and outside states', async () => {
  const {elements,currentState,runInterval}=await loadApp({geoEnabled:true,fineLocationGranted:true,backgroundLocationGranted:true,geofenceMonitoringActive:true});

  assert.equal(elements.geofenceStatusText.textContent,'DETERMINING WORK AREA');
  assert.equal(elements.geofenceStatus.className,'geofence-status warning');

  Object.assign(currentState,{geofenceStateKnown:true,insideGeofence:true});
  runInterval();
  assert.equal(elements.geofenceStatusText.textContent,'INSIDE WORK AREA');
  assert.equal(elements.geofenceStatus.className,'geofence-status inside');

  currentState.insideGeofence=false;
  runInterval();
  assert.equal(elements.geofenceStatusText.textContent,'OUTSIDE WORK AREA');
  assert.equal(elements.geofenceStatus.className,'geofence-status outside');
});

test('today shows the closed-day balance and today\'s difference', async () => {
  const day=(h1,m1,h2,m2)=>({start:new Date(2026,11,10,h1,m1).getTime(),end:new Date(2026,11,10,h2,m2).getTime()});
  const {elements}=await loadApp({}, {days:{'2026-12-10':{goal:480,sessions:[day(8,0,17,30)]}},adjustments:[{id:1,day:'2026-12-01',minutes:-60,note:'x'}]});
  assert.equal(elements.balance.textContent,'+0:30');
  assert.equal(elements.balanceToday.textContent,'today -8:00');
});

test('saving settings sends seven weekday goals in minutes', async () => {
  const {get,calls}=await loadApp();
  get('goalW1').value='7.5'; get('breakHours').value='2';
  await get('saveSettings').onclick();
  const [,o]=calls.find(c=>c[0]==='configure');
  assert.deepEqual([...o.week],[0,450,480,480,480,480,0]);
  assert.equal(o.breakMinutes,120);
});

test('reset day waits for the undo window and can be cancelled', async () => {
  const {get,calls,timers}=await loadApp();
  get('resetDay').onclick();
  get('undoBtn').onclick();
  assert.equal(calls.some(c=>c[0]==='resetDay'),false);
  get('resetDay').onclick();
  await timers.filter(Boolean).at(-1)();
  assert.equal(calls.some(c=>c[0]==='resetDay'),true);
});
