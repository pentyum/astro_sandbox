const test = require('node:test');
const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {resolve} = require('node:path');
const modulePath = resolve(__dirname, '../../main/resources/static/sky-canvas.js');
const sky = import('data:text/javascript;base64,' + readFileSync(modulePath).toString('base64'));

function drawing(labels) {
  const gradient = () => ({addColorStop() {}});
  return {
    createLinearGradient:gradient, createRadialGradient:gradient,
    fillRect(){}, beginPath(){}, moveTo(){}, lineTo(){}, stroke(){}, arc(){}, fill(){}, save(){}, restore(){},
    measureText:name => ({width:name.length*12}),
    strokeText(){}, fillText:(name,x,y)=>labels.push({name,x,y})
  };
}

test('only God view draws star and system names, even if privileged rows are still on screen', async () => {
  const {drawSky,prepareSkyRows,archiveRows} = await sky;
  const rows=archiveRows([{ref:'star:1',name:'天狼星',starLabel:'天狼星',az:0,alt:30,mag:-1},
    {ref:'star:2',name:'暗星',az:5,alt:24,mag:5},{ref:'body:mars',name:'火星',az:10,alt:29,mag:1}]);
  const view={az:0,alt:30,fov:80,mode:'sky',grid:false,stars:prepareSkyRows(rows),
    world:{skyKeys:{'body:mars':'mars'}},names:{mars:{key:'mars',name:'火星',kind:'planet',colour:'#ffffff'}}};
  const labels=[];
  const render=godView => {labels.length=0;drawSky(drawing(labels),650,400,{...view,godView});return labels.map(l=>l.name);};
  assert(render(true).includes('天狼星'));
  assert(labels.some(l=>l.name==='火星'));
  assert(!labels.some(l=>l.name==='暗星'));
  for(const flag of [false,undefined])assert(!render(flag).some(name=>['天狼星','火星','暗星'].includes(name)));
});

test('crowded labels stay on canvas and favour the brightest candidates independent of input order',async()=>{
  const {drawSky,prepareSkyRows}=await sky, names=[];
  const rows=Array.from({length:9},(_,i)=>({id:'s'+i,starLabel:'星'+i,mag_g:i/5,az_deg:340,alt_deg:31}));
  function render(rows){
    names.length=0;
    drawSky(drawing(names),320,220,{mode:'galaxy',godView:true,az:0,alt:30,fov:60,stars:prepareSkyRows(rows),names:{}});
    return names.map(p=>p.name);
  }
  const ordered=render(rows);
  assert(ordered.length>0 && ordered.length<rows.length);
  assert.deepEqual(ordered,rows.slice(0,ordered.length).map(r=>r.starLabel));
  assert.deepEqual(render(rows.reverse()),ordered);
  for(let i=0;i<names.length;i++){
    const a=names[i];assert(a.x>=0 && a.x+24<=320 && a.y>=8 && a.y<=212);
    for(const b of names.slice(i+1))assert(Math.abs(a.x-b.x)>=24 || Math.abs(a.y-b.y)>=16);
  }
});

test('Gaia captions show the first four digits even when identical and preserve distinct picked objects',async()=>{
  const {drawSky,prepareSkyRows,compactGaiaLabel}=await sky;
  const a='Gaia DR3 1234567890123456789', b='Gaia DR3 1734567890123456789';
  const c='Gaia DR3 1234567890123456790';
  for(const name of ['天狼星','HIP 12345','Gaia DR3 1234','Gaia DR3 1234567890123456789 b']){
    assert.equal(compactGaiaLabel(name),name);
  }
  assert.equal(compactGaiaLabel('Gaia DR3 0123456789'),'Gaia DR3 0123...');
  const rows=[a,b,c].map((name,i)=>({id:'s'+i,starLabel:name,display_name:name,az_deg:330+i*28,alt_deg:30,mag_g:1}));
  const labels=[],view={mode:'galaxy',az:0,alt:30,fov:100,stars:prepareSkyRows(rows),names:{}};
  const points=drawSky(drawing(labels),1000,580,{...view,godView:true});
  assert.deepEqual(labels.map(p=>p.name).sort(),['Gaia DR3 1234...','Gaia DR3 1234...','Gaia DR3 1734...']);
  assert.deepEqual(points.map(p=>p.name).sort(),[a,b,c].sort());
  labels.length=0;
  drawSky(drawing(labels),1000,580,{...view,godView:false});
  assert.equal(labels.length,0);
});

test('resolved limbs follow the local tangent directions away from the centre of the sky view',async()=>{
  const {skyProjection,skyVector}=await sky;
  const camera=skyProjection({az:35,alt:22,fov:100},1000,620);
  const dir=skyVector(84,51),right=skyVector(174,0),down=skyVector(84,-39);
  const centre=camera.project(...dir);
  for(const v of [right,down]){
    const d=1e-6,plus=camera.project(...dir.map((q,i)=>q+d*v[i])),minus=camera.project(...dir.map((q,i)=>q-d*v[i]));
    const tangent=camera.tangent(...v,centre);
    for(let i=0;i<2;i++)assert(Math.abs((plus[i]-minus[i])/(2*d)-camera.f/centre[2]*tangent[i])<1e-5);
  }
});
