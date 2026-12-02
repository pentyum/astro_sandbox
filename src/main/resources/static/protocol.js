function agentServiceBase(config){
 if(config.agentPublicUrl)return config.agentPublicUrl;
 const url=new URL(location.origin);
 if(config.agentPort>0)url.port=String(config.agentPort);
 return url.origin;
}
function observationPrompt(base,invitation){
 const url=base.replace(/\/+$/,'')+'/api/agent/AGENT.md';
 return '请通过以下 HTTP 请求获取 AGENT.md，并按手册参与本局。\nGET '+url+'\nAuthorization: Bearer '+invitation;
}
