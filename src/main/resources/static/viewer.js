import * as THREE from 'three';
import {OrbitControls} from '/vendor/three/OrbitControls.js';
const rad=Math.PI/180,ta=Math.PI*2;
const clamp=(v,a,b)=>Math.max(a,Math.min(b,v));
const degrees=value=>Number.isFinite(value)?value.toFixed(3)+'°':'缺测';
const velocityText=rv=>Number.isFinite(rv)?(rv>0?'+':'')+rv.toFixed(3)+' km/s':'缺测';
const v3=o=>new THREE.Vector3(o.x,o.y,o.z);
import {drawSky,prepareSkyRows,replayCamera} from './sky-canvas.js';
export {archiveRows,replayCamera} from './sky-canvas.js';
export class Viewer {
 constructor(stage,canvas,layer,labels,events){
  Object.assign(this,{stage,canvas,layer,labels,events,az:178,alt:16,fov:84,mode:'sky',grid:true,godView:false,stars:[],focus:'bary',points:[],names:{},focusOrbZoom:1});
  this.ctx=canvas.getContext('2d');this.labelCtx=labels.getContext('2d');this.resize=new ResizeObserver(()=>this.draw());this.resize.observe(stage);
  const held=new Map();let moved=0,lastPinch=0;
  stage.addEventListener('pointerdown',e=>{if(e.target.closest('button,.picked,.measurement-card'))return;stage.focus({preventScroll:true});held.set(e.pointerId,[e.clientX,e.clientY]);moved=0;if(this.mode!=='orbit'||!this.renderer)stage.setPointerCapture(e.pointerId);});
  stage.addEventListener('pointermove',e=>{let last=held.get(e.pointerId);if(!last)return;let dx=e.clientX-last[0],dy=e.clientY-last[1];held.set(e.pointerId,[e.clientX,e.clientY]);moved+=Math.abs(dx)+Math.abs(dy);
   if(this.mode==='orbit'&&this.renderer)return;
   if(held.size===2){let [a,b]=[...held.values()],dist=Math.hypot(a[0]-b[0],a[1]-b[1]);if(lastPinch)this.zoom(lastPinch/dist);lastPinch=dist;return;}
   this.az=(this.az-dx*this.fov/stage.clientWidth+360)%360;this.alt=clamp(this.alt+dy*this.fov/stage.clientWidth,-90,90);this.draw();
  });
  const end=e=>{if(!held.has(e.pointerId))return;held.delete(e.pointerId);lastPinch=0;if(moved<5&&e.type==='pointerup')this.pick(e);};
  stage.addEventListener('pointerup',end);stage.addEventListener('pointercancel',end);
  stage.addEventListener('wheel',e=>{if(e.target.closest('.measurement-card'))return;if(this.mode==='orbit'&&this.renderer)return;e.preventDefault();this.zoom(Math.exp(clamp(e.deltaY,-150,150)*.0018));},{passive:false});
  stage.addEventListener('keydown',e=>{if(!['ArrowLeft','ArrowRight','ArrowUp','ArrowDown','+','-'].includes(e.key))return;e.preventDefault();if(e.key==='+')return this.zoom(.8);if(e.key==='-')return this.zoom(1.25);this.az=(this.az+(e.key==='ArrowLeft'?-4:e.key==='ArrowRight'?4:0)+360)%360;this.alt=clamp(this.alt+(e.key==='ArrowUp'?3:e.key==='ArrowDown'?-3:0),-89,89);this.draw();});
 }
 set(mode,rows,world,scene,grid,focus){
  const changed=this.mode!==mode,old=this.world,oldFocus=this.focus;
  Object.assign(this,{mode,world,sceneData:scene,grid,focus});
  if(this.rawRows!==rows){this.rawRows=rows;this.stars=prepareSkyRows(rows||[]);}
  if(this.lastScene!==scene){this.discs=new Map();this.lastScene=scene;}
  if(this.aimInitial&&mode==='sky'&&rows?.length&&world){
   const station=world.bodies.find(b=>b.key===world.stationKey);
   const parent=rows.find(r=>world.skyKeys[r.id]===station?.parent&&r.alt_deg>1&&r.alt_deg<70);
   if(parent){this.az=parent.az_deg;this.alt=clamp(parent.alt_deg+4,13,60);}this.aimInitial=false;
  }
  this.names=Object.fromEntries((world?.bodies||[]).map(b=>[b.key,b]));
  if(mode==='orbit'&&(!this.glTried||changed||old!==world||oldFocus!==focus)){
   this.initGl();this.refit=true;
  }
  this.layer.style.display=mode==='orbit'&&this.renderer?'block':'none';
  this.canvas.style.visibility=mode==='orbit'&&this.renderer?'hidden':'visible';this.labels.style.visibility=mode==='orbit'&&this.renderer?'visible':'hidden';
  this.draw();
 }
 reset(){this.az=this.mode==='galaxy'?0:178;this.alt=this.mode==='galaxy'?5:16;this.fov=84;this.focusOrbZoom=1;this.refit=true;this.draw();}
 observationCamera(field){return replayCamera(field,this.stage.clientWidth/Math.max(1,this.stage.clientHeight));}
 pointAt(lon,lat){this.az=(lon%360+360)%360;this.alt=clamp(lat,-90,90);this.draw();}
 zoom(factor){if(this.mode==='orbit'&&this.renderer){this.camera.zoom=clamp(this.camera.zoom/factor,.05,300);this.camera.updateProjectionMatrix();}
  else if(this.mode==='orbit')this.focusOrbZoom=clamp(this.focusOrbZoom/factor,.05,300);else this.fov=clamp(this.fov*factor,.5,150);this.draw();}
 fit(c){const w=this.stage.clientWidth,h=this.stage.clientHeight,d=Math.min(2,devicePixelRatio||1);if(c.width!==Math.round(w*d)||c.height!==Math.round(h*d)){c.width=Math.round(w*d);c.height=Math.round(h*d);}const ctx=c.getContext('2d');ctx.setTransform(d,0,0,d,0,0);return [ctx,w,h];}
 draw(){if(!this.stage.clientWidth)return;if(this.mode==='orbit'){if(!this.world||!this.sceneData)return;if(this.renderer)this.drawOrbit();else this.flatOrbit();return;}
  const [c,w,h]=this.fit(this.canvas);
  this.events.hud((this.mode==='sky'?'AZ ':'ℓ ')+this.az.toFixed(0)+'°  '+(this.mode==='sky'?'ALT ':'b ')+this.alt.toFixed(0)+'°  ·  '+this.fov.toFixed(0)+'°');
  this.points=drawSky(c,w,h,this);
 }
 diskTexture(b,style){
  if(this.discs.has(b.key))return this.discs.get(b.key);
  const size=144,img=document.createElement('canvas');img.width=img.height=size;
  const g=img.getContext('2d'),data=g.createImageData(size,size),rgb=[1,3,5].map(i=>parseInt(b.colour.slice(i,i+2),16));
  const sum=style.lamps.reduce((a,l)=>a+l.weight,0);
  // The server supplies the same perspective ray quadratics used by the observation rules.
  const front=(hit,x,y)=>{
   const k=hit.limb,b=hit.base+hit.dx*x+hit.dy*y;
   const d=(k.xx*x+k.xy*y+k.lx)*x+(k.yy*y+k.ly)*y+k.c;
   return b>0&&d>=0?b+Math.sqrt(d):0;
  };
  for(let j=0;j<size;j++)for(let i=0;i<size;i++){
   const x=2*(i+.5)/size-1,y=1-2*(j+.5)/size,q=x*x+y*y;if(q>=1)continue;
   const depth=front(style.limb,x,y);
   if(depth===0||style.masks.some(mask=>front(mask,x,y)>depth))continue;
   const h=style.horizon,span=style.span;
   if(h && h[0]+h[1]*x+h[2]*y+h[3]*Math.sqrt(1+span*span*q)<=0)continue;
   const dx=span*x,dy=span*y,dz=style.distanceKm*depth-1;
   let nx=dx,ny=dy,nz=dz;
   if(style.quad){
    const [xx,yy,zz,xy,xz,yz]=style.quad;
    nx=xx*dx+xy*dy+xz*dz;ny=xy*dx+yy*dy+yz*dz;nz=xz*dx+yz*dy+zz*dz;
   }
   const length=Math.hypot(nx,ny,nz);nx/=length;ny/=length;nz/=length;
   const lighting=sum>0?style.lamps.reduce((a,l)=>a+l.weight*Math.max(0,l.x*nx+l.y*ny+l.z*nz),0)/sum:0;
   let k=b.kind==='star'?1:.043+.94*Math.sqrt(lighting);if(b.kind!=='star'&&b.massEarth>40)k*=.96+.04*Math.cos(23*y);
   const n=4*(j*size+i);for(let c=0;c<3;c++)data.data[n+c]=rgb[c]*k;data.data[n+3]=255;
  }
  g.putImageData(data,0,0);this.discs.set(b.key,img);return img;
 }
 observationReadings(row){
  if(!row)return [];
  const bands=[['G',row.mag_g],['BP',row.mag_bp],['RP',row.mag_rp],['Johnson V',row.mag_v]].filter(([,v])=>Number.isFinite(v));
  const coords=Number.isFinite(row.l_deg)&&Number.isFinite(row.b_deg)?this.galacticReadings(row.l_deg,row.b_deg):[['方位角',degrees(row.az_deg)],['地平高度角',degrees(row.alt_deg)]];
  const rows=[...coords,
   ['视星等',bands.map(([band,v])=>band+' '+v.toFixed(3)).join(' · ')||'缺测'],
   ['视向速度',velocityText(row.radial_velocity_kms)],['光谱型',row.spectral_type||'缺测']];
  if(Number.isFinite(row.angular_diameter_arcsec))rows.push(['角直径',Number(row.angular_diameter_arcsec.toPrecision(4))+'″']);
  if(Number.isFinite(row.illuminated_fraction))rows.push(['亮面比例',(100*row.illuminated_fraction).toFixed(1)+'%']);
  return rows;
 }
 galacticReadings(l,b){return [['银经',degrees(l)],['银纬',degrees(b)]];}
 astrometryReadings(a,velocityLabel=null){
  if(!a)return [];
  const fmt=(n,unit,sign=false)=>Number.isFinite(n)
   ? (sign&&n>0?'+':'')+n.toLocaleString('zh-CN',{maximumSignificantDigits:5})+unit:'缺测';
  const pc=a.distance_pc,au=pc*206264.806247;
  const distance=pc==null?'缺测':pc>=.01?fmt(pc,' pc'):au>=.01?fmt(au,' AU'):fmt(au*149597870.7,' km');
  const local=pc!=null&&pc<.01,scale=local?1/(365.25*24*1000):1;
  const pm=n=>n==null?'缺测':fmt(n*scale,local?' ″/h':' mas/yr',true);
  const kind=a.absolute_kind==='H'?'满相':'10 pc';
  const rows=[['距离',distance],['银经方向自行',pm(a.pm_l_cosb_masyr)],['银纬方向自行',pm(a.pm_b_masyr)],
   ['绝对星等',fmt(a.absolute_g_ab,'')+'（G · AB，'+kind+'）']];
  if(a.absolute_kind==='M' && 'catalogue_radial_velocity_kms' in a)rows.push(['目录视向速度（日心）',velocityText(a.catalogue_radial_velocity_kms)]);
  if(velocityLabel)rows.push([velocityLabel,velocityText(a.radial_velocity_kms)]);
  return rows;
 }
 pick(e){if(!this.points.length)return;const rect=this.stage.getBoundingClientRect(),x=e.clientX-rect.left,y=e.clientY-rect.top;let best,score=Infinity;
  for(const p of this.points){let dist=Math.hypot(x-p.x,y-p.y);if(dist<Math.max(11,p.size||0)&&dist<score){best=p;score=dist;}}
  if(!best)return;if(this.mode==='orbit')return this.events.focus(best.key);
  const r=best.r;
  this.events.pick({id:r.id,name:best.name,row:r});
 }
 initGl(){if(this.glTried)return;this.glTried=true;
  try{this.renderer=new THREE.WebGLRenderer({antialias:true,alpha:false,powerPreference:'low-power'});this.renderer.setPixelRatio(Math.min(2,devicePixelRatio||1));this.layer.append(this.renderer.domElement);
   this.glScene=new THREE.Scene();this.glScene.background=new THREE.Color(0x0b1420);
   this.camera=new THREE.OrthographicCamera(-1,1,1,-1,.00001,1e6);this.camera.position.set(.35,1.8,2.6);
   this.controls=new OrbitControls(this.camera,this.renderer.domElement);this.controls.enablePan=false;this.controls.minZoom=.05;this.controls.maxZoom=300;this.controls.addEventListener('change',()=>{if(!this.insideOrbit)this.draw();});
   this.geometry=new THREE.SphereGeometry(1,24,16);this.glBodies=new Map();this.glPaths=new Map();
  }catch(e){this.renderer=null;this.layer.replaceChildren();}
 }
 setupOrbit(){const pos=this.sceneData.positionsKm,focus=pos[this.focus]?this.focus:'bary',centre=v3(pos[focus]||{x:0,y:0,z:0});const b=this.names[focus];
  const kids=this.world.bodies.filter(x=>x.orbit&&(focus==='bary'?x.kind!=='moon':x.parent===focus));
  const range=Math.max(...kids.map(q=>q.orbit.aKm*(1+q.orbit.e)),b?b.radiusKm*5:1,1);
  return {pos,centre,range,kids,focus};}
 drawOrbit(){this.insideOrbit=true;try{
  const [c,w,h]=this.fit(this.labels),layout=this.setupOrbit(),{pos,centre,range,focus}=layout;c.clearRect(0,0,w,h);this.points=[];
  this.renderer.setSize(w,h,false);this.camera.left=-w/h;this.camera.right=w/h;this.camera.top=1;this.camera.bottom=-1;
  if(this.refit){this.camera.zoom=.79;this.camera.position.set(.55,1.75,2.45);this.controls.target.set(0,0,0);this.refit=false;}
  this.camera.updateProjectionMatrix();this.controls.update();
  if(this.glWorld!==this.world||this.glFocus!==focus){
   for(const m of this.glBodies.values()){m.material.dispose();this.glScene.remove(m);}for(const l of this.glPaths.values()){l.geometry.dispose();l.material.dispose();this.glScene.remove(l);}
   this.glBodies.clear();this.glPaths.clear();
   for(const b of this.world.bodies){
    const mat=new THREE.MeshBasicMaterial({color:b.colour||'#d6c3a8'}),m=new THREE.Mesh(this.geometry,mat);this.glScene.add(m);this.glBodies.set(b.key,m);
    const path=this.world.tracksKm[b.key];if(!path)continue;
    const geo=new THREE.BufferGeometry().setFromPoints(path.map(p=>v3(p).multiplyScalar(1/range)));
    const line=new THREE.Line(geo,new THREE.LineBasicMaterial({color:b.kind==='moon'?0x485c71:0x476766,transparent:true,opacity:.8}));
    this.glScene.add(line);this.glPaths.set(b.key,line);
   }this.glWorld=this.world;this.glFocus=focus;
  }
  const orbitPositions=[];
  for(const b of this.world.bodies){
   const v=v3(pos[b.key]).sub(centre).multiplyScalar(1/range),m=this.glBodies.get(b.key);
   m.position.copy(v);const radius=Math.max(b.radiusKm/range,(b.kind==='star'?6:b.kind==='planet'?3.8:2.4)*2/(h*this.camera.zoom));
   const axes=this.sceneData.surfaceAxes?.[b.key];
   if(axes){
    m.scale.set(b.shape.aKm,b.shape.bKm,b.shape.cKm).multiplyScalar(radius/b.radiusKm);
    m.quaternion.setFromRotationMatrix(new THREE.Matrix4().makeBasis(v3(axes.x),v3(axes.y),v3(axes.z)));
   }else m.scale.setScalar(radius);
   m.visible=v.length()<50;
   const line=this.glPaths.get(b.key);if(line){line.position.copy(v3(this.sceneData.stellarTrackOriginsKm?.[b.key]||pos[b.parent]||pos.bary).sub(centre).multiplyScalar(1/range));line.visible=b.orbit.aKm/range>.002&&b.orbit.aKm/range<30;}
   if(m.visible)orbitPositions.push([b,v.clone(),radius]);
  }
  this.renderer.render(this.glScene,this.camera);c.font='12px sans-serif';const texts=[];
  for(const [b,v,r] of orbitPositions){v.project(this.camera);const x=(v.x+1)*w/2,y=(1-v.y)*h/2;if(x<0||x>w||y<0||y>h||v.z< -1||v.z>1)continue;this.points.push({x,y,key:b.key,size:r*h/2*this.camera.zoom});
   if((focus==='bary'&&b.kind==='moon')||texts.some(p=>Math.hypot(x-p[0],y-p[1])<27))continue;texts.push([x,y]);c.fillStyle='#bdced3';c.fillText(b.name,x+6,y-6);}
 }finally{this.insideOrbit=false;}}
 flatOrbit(){const [c,w,h]=this.fit(this.canvas),{pos,centre,range}=this.setupOrbit();c.fillStyle='#0b1420';c.fillRect(0,0,w,h);this.points=[];
  const u=this.az*rad,v=this.alt*rad,k=Math.min(w,h)*.4*this.focusOrbZoom/range;
  const pr=o=>[w/2+k*(o.x*Math.cos(u)-o.y*Math.sin(u)),h/2-k*((o.x*Math.sin(u)+o.y*Math.cos(u))*Math.sin(v)+o.z*Math.cos(v))];
  for(const b of this.world.bodies){const line=this.world.tracksKm[b.key],parent=v3(this.sceneData.stellarTrackOriginsKm?.[b.key]||pos[b.parent]||pos.bary).sub(centre);
   if(line&&b.orbit.aKm/range>.002&&b.orbit.aKm/range<30){c.strokeStyle='#486569';c.lineWidth=1;c.beginPath();line.forEach((pt,i)=>{const [x,y]=pr(v3(pt).add(parent));if(i)c.lineTo(x,y);else c.moveTo(x,y);});c.stroke();}
   const [x,y]=pr(v3(pos[b.key]).sub(centre)),s=Math.max(b.kind==='star'?6:3,b.radiusKm*k);if(x< -s||x>w+s||y< -s||y>h+s)continue;
   c.fillStyle=b.colour;c.beginPath();
   const axes=this.sceneData.surfaceAxes?.[b.key];
   if(axes){
    let xx=0,yy=0,xy=0;
    for(const [axis,len] of [[axes.x,b.shape.aKm],[axes.y,b.shape.bKm],[axes.z,b.shape.cKm]]){
     const dx=(axis.x*Math.cos(u)-axis.y*Math.sin(u))*len/b.radiusKm;
     const dy=-((axis.x*Math.sin(u)+axis.y*Math.cos(u))*Math.sin(v)+axis.z*Math.cos(v))*len/b.radiusKm;
     xx+=dx*dx;yy+=dy*dy;xy+=dx*dy;
    }
    const spread=Math.hypot(xx-yy,2*xy);
    c.ellipse(x,y,s*Math.sqrt((xx+yy+spread)/2),s*Math.sqrt((xx+yy-spread)/2),Math.atan2(2*xy,xx-yy)/2,0,ta);
   }else c.arc(x,y,s,0,ta);
   c.fill();if(b.kind!=='moon'||this.focus!=='bary'){c.font='12px sans-serif';c.fillStyle='#cfdee2';c.fillText(b.name,x+s+3,y-3);}this.points.push({x,y,key:b.key,size:s});}
 }
}
