document.getElementById('signup').addEventListener('submit',async event=>{
 event.preventDefault();const form=event.target;
 try{const r=await fetch('/api/signup',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(Object.fromEntries(new FormData(form)))});
 if(!r.ok)throw Error((await r.json()).error||'注册失败');location.replace('/account');}
 catch(e){form.querySelector('[role=alert]').textContent=e.message;}
});
