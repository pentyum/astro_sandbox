const form=document.getElementById('replay-form');
form.addEventListener('submit',async event=>{
 event.preventDefault();
 const button=form.querySelector('button'),error=document.getElementById('key-error');
 button.disabled=true;error.textContent='';
 try{
  const r=await fetch('/api/replay/session',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({sessionKey:form.elements.sessionKey.value.trim()})});
  if(!r.ok)throw Error((await r.json()).error||'无法打开这次运行');
  form.reset();location.replace('/replay');
 }catch(e){error.textContent=e.message;}finally{button.disabled=false;}
});
