// Reader for our two-HDU product. FITS y increases up, canvas y increases down.
function readObservationImage(buffer){
 const block=2880,view=new DataView(buffer);
 const header=offset=>{
  const text=new TextDecoder('ascii').decode(buffer.slice(offset,offset+block)),h={};
  for(let i=0;i<block;i+=80){
   const key=text.slice(i,i+8).trim();
   if(key==='END')return h;
   h[key]=text.slice(i+10,i+30).trim().replaceAll("'","").trim();
  }
  throw Error('图像头不完整');
 };
 const h=header(0),n=Number(h.NAXIS1);
 if(h.SIMPLE!=='T'||n!==2048||Number(h.NAXIS2)!==n||h.BITPIX!=='-32'||h.BUNIT!=='Jy')throw Error('图像格式不匹配');
 const extension=block+Math.ceil(4*n*n/block)*block,dq=header(extension);
 if(dq.EXTNAME!=='DQ'||Number(dq.NAXIS1)!==n||Number(dq.NAXIS2)!==n||dq.BITPIX!=='8'||
    buffer.byteLength!==extension+block+Math.ceil(n*n/block)*block)throw Error('图像掩码不完整');
 const mask=new Uint8Array(buffer,extension+block,n*n),pixels=new Float32Array(n*n);
 let peak=0;
 for(let i=0;i<pixels.length;i++){
  const v=view.getFloat32(block+i*4,false);
  pixels[i]=v;
  if(!mask[i]&&v>peak)peak=v;
 }
 return {h,n,mask,pixels,peak};
}

class FitsViewer extends HTMLElement{
 connectedCallback(){
  if(this.canvas)return;
  this.innerHTML='<div class="fits-area"><canvas aria-label="FITS 图像预览"></canvas></div>'+
   '<div class="fits-toolbar"><span role="status"></span><button type="button" data-retry hidden>重新加载</button>'+
   '<label>拉伸<input type="range" min="-4" max="5" step=".25" value="0"></label>'+
   '<button type="button" data-zoom>原大</button><a download>下载 FITS ↓</a></div>';
  this.area=this.querySelector('.fits-area');
  this.canvas=this.querySelector('canvas');
  this.notice=this.querySelector('span');
  this.download=this.querySelector('a');
  this.retry=this.querySelector('[data-retry]');
  this.stretch=this.querySelector('input');
  this.zoom=this.querySelector('[data-zoom]');
  this.stretch.onchange=()=>this.draw();
  this.zoom.onclick=()=>{
   const full=this.area.classList.toggle('actual');
   this.zoom.textContent=full?'适应':'原大';
   if(full){
    this.area.scrollLeft=(this.canvas.width-this.area.clientWidth)/2;
    this.area.scrollTop=(this.canvas.height-this.area.clientHeight)/2;
   }
  };
  this.canvas.onpointermove=e=>{
   if(!this.frame)return;
   const rect=this.canvas.getBoundingClientRect(),{n,pixels,mask}=this.frame;
   const x=Math.floor((e.clientX-rect.left)*n/rect.width),y=n-1-Math.floor((e.clientY-rect.top)*n/rect.height);
   if(x<0||x>=n||y<0||y>=n)return;
   const i=y*n+x;
   this.notice.textContent='('+ (x+1)+', '+(y+1)+') · '+pixels[i].toPrecision(5)+' Jy'+(mask[i]?' · 饱和':'');
  };
  this.canvas.onpointerleave=()=>{if(this.frame)this.notice.textContent=this.label;};
  for(const type of ['pointerdown','pointermove','pointerup','click','wheel','dblclick'])
   this.addEventListener(type,e=>e.stopPropagation());
 }
 disconnectedCallback(){this.clear();}
 clear(){
  this.request?.abort();this.request=null;this.frame=null;
  if(this.url)URL.revokeObjectURL(this.url);
  this.url=null;this.hidden=true;
  this.download?.removeAttribute('href');
  if(this.retry)this.retry.onclick=null;
 }
 async load(input){
  this.clear();
  if(!input)return;
  this.hidden=false;
  this.canvas.hidden=this.stretch.disabled=this.zoom.disabled=true;
  this.area.classList.remove('actual');this.zoom.textContent='原大';
  this.notice.textContent='正在读取 FITS…';this.retry.hidden=true;
  const request=this.request=new AbortController();
  try{
   const res=await fetch(input.url,{signal:request.signal,headers:input.headers,credentials:input.headers?'omit':'same-origin',cache:'no-store',redirect:'error'});
   if(!res.ok)throw Error('图像读取失败 '+res.status);
   const buffer=await res.arrayBuffer();
   const digest=input.sha256||res.headers.get('X-Image-SHA256');
   if(crypto.subtle&&digest){
    const hash=new Uint8Array(await crypto.subtle.digest('SHA-256',buffer));
    if(Array.from(hash,b=>b.toString(16).padStart(2,'0')).join('')!==digest)throw Error('图像校验失败');
   }
   if(request.signal.aborted)return;
   this.frame=readObservationImage(buffer);
   this.download.download='observation-'+input.step+'.fits';
   this.url=URL.createObjectURL(new Blob([buffer],{type:'application/fits'}));
   this.download.href=this.url;
   const {h}=this.frame;
   this.label=h.FILTER+' · '+Number(h.EXPTIME)+' s · '+Number(h.PIXSCALE).toFixed(2)+'″/px · 红色为饱和像素';
   this.notice.textContent=this.label;
   this.canvas.hidden=this.stretch.disabled=this.zoom.disabled=false;
   this.draw();
  }catch(e){
   if(request.signal.aborted)return;
   this.notice.textContent=e.message;
   this.retry.hidden=false;this.retry.onclick=()=>this.load(input);
  }
 }
 draw(){
  if(!this.frame)return;
  const {h,n,pixels,mask,peak}=this.frame;
  this.canvas.width=this.canvas.height=n;
  const ctx=this.canvas.getContext('2d'),out=ctx.createImageData(n,n);
  const noise=Number(h.RDNOISE)*Number(h.JYPERE),scale=Math.max(noise*2,peak/5000,1e-30)*2**(-Number(this.stretch.value));
  for(let y=0;y<n;y++)for(let x=0;x<n;x++){
   const i=y*n+x,k=((n-1-y)*n+x)*4;
   const v=48*Math.asinh(Math.max(0,pixels[i]-noise)/scale);
   out.data[k]=mask[i]?255:v;out.data[k+1]=out.data[k+2]=mask[i]?64:v;out.data[k+3]=255;
  }
  ctx.putImageData(out,0,0);
 }
}
customElements.define('fits-viewer',FitsViewer);
