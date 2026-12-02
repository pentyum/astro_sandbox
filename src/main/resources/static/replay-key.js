const form=document.getElementById('replay-form');
form.addEventListener('submit',async event=>{
 event.preventDefault();
 const button=form.querySelector('button'),error=document.getElementById('key-error');
 button.disabled=true;error.textContent='';
 try{
  const r=await fetch('/api/replay/session',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({runKey:form.elements.runKey.value.trim()})});
  const result=await r.json();
  if(result.spectatorLoginRequired){location.replace('/spectator/login?next=replay');return;}
  if(!r.ok)throw Error(result.error||'无法打开这次运行');
  form.reset();location.replace('/replay');
 }catch(e){error.textContent=e.message;}finally{button.disabled=false;}
});
