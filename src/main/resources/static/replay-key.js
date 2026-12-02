function closeReplay(){
 const previous=document.referrer ? new URL(document.referrer) : null;
 const nav=window.navigation;
 const last=nav?.entries()[nav.currentEntry?.index-1]?.url;
 if(previous?.origin===location.origin && last===previous.href && ['/watch','/observe','/spectator/login'].includes(previous.pathname)){
  history.back();
 }else if(previous?.origin===location.origin && ['/watch','/observe'].includes(previous.pathname)){
  location.replace(previous.pathname);
 }else{
  location.replace('/');
 }
}
document.getElementById('close-replay').addEventListener('click',closeReplay);
document.addEventListener('keydown',event=>{
 if(event.key==='Escape'&&!event.isComposing){event.preventDefault();closeReplay();}
});
const form=document.getElementById('replay-form');
form.addEventListener('submit',async event=>{
 event.preventDefault();
 const button=form.querySelector('button'),error=document.getElementById('key-error');
 button.disabled=true;error.textContent='';
 try{
  const r=await fetch('/api/replay/session',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({runKey:form.elements.runKey.value.trim()})});
  const result=await r.json();
  if(!r.ok)throw Error(result.error||'无法打开这次运行');
  form.reset();location.replace('/replay');
 }catch(e){error.textContent=e.message;}finally{button.disabled=false;}
});
fetch('/api/replay/self',{cache:'no-store'}).then(r=>r.json()).then(grant=>{
 if(grant.view==='spectator'){
  document.getElementById('spectator-entry').hidden=true;
  document.getElementById('spectator-exit').hidden=false;
 }
}).catch(()=>{});
