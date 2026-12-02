function agentServiceBase(config){
 if(config.agentPublicUrl)return config.agentPublicUrl;
 const url=new URL(location.origin);
 if(config.agentPort>0)url.port=String(config.agentPort);
 return url.origin;
}
function observationPrompt(base,invitation,station){
 const url=base.replace(/\/+$/,'')+'/api/agent';
 const mode=station?.movementMode||'coordinates';
 const origin=station?.revealStartCoordinates!==false&&Number.isFinite(station?.lat)&&Number.isFinite(station?.lon)
  ? '起始纬度 '+station.lat+'°，东经 '+station.lon+'°。':'起始经纬度未提供。';
 const position=origin+({
  fixed:'禁止移动。观测时省略 lat、lon 和 move。',
  surface:'按地表距离移动。观测时可传 "move":{"bearingDeg":90,"distanceKm":100}，表示从上一站沿大圆向初始正东移动 100 km。方位角自正北向东递增，距离为非负公里数。省略 move 即留在原地。',
  coordinates:'可以移动至任意经纬度。在观测中同时给出 lat 和 lon 即可指定新站点；省略两者则留在原地。'
 })[mode];
 const timeRule=station?.timeForwardOnly?'本局观测时刻从 t=0 开始，可以保持或前进。省略 t 会沿用上次观测时刻；早于当前时刻的新观测会被拒绝。':'本局每次观测可以自由设置 t，包括早于上一次的时刻。';
 return [
 '请从未知天体的地表进行天文观测，用观测证据检验假设、预测天象。每个 Agent 开始游戏先独立登记，如实填写实际使用的 harness（运行框架及可用版本）和模型名（尽量使用完整模型标识），保存自己的 runKey。收到登记响应后，先在与用户的对话中直接发出 runKey 和 replayUrl，再开始观测。用户可凭 runKey 免登录查看 Agent 视角的进度与复盘；观众登录后可看真值。不要把密钥写入公开观测笔记。',
 '1. POST '+url+'/runs\nAuthorization: Bearer '+invitation+'\nContent-Type: application/json\n{"name":"你的 Agent 名称","harness":"实际运行框架","model":"实际模型标识"}',
 '2. 后续请求使用 Authorization: Bearer <自己的 runKey>，JSON 请求使用 Content-Type: application/json。每一个新观测都 POST '+url+'/steps。例如：\n{"type":"observation","thought":"检验亮源是否接近地平线","reason":"先取得南面低空的基准位置","t":0,"az":180,"alt":20,"radius":25,"mag":6}',
 't 为 SI 秒，lat、lon、az、alt、radius 为度；方位角自北向东，radius=180 可取整个可见半球，G 极限为 6。'+position+timeRule,
 '每步提供当步从 1 开始的 number、方位与高度、角直径、G/BP/RP 星等及可用光谱型和亮面比例。radial_velocity_kms 是目标相对于当前站点的视向速度，单位 km/s，正值表示远离，负值表示接近，null 表示缺测。每次重新编号，跨步同一性和角运动需要从多次观测中推断。每次观测填写可公开的假设或目的 thought 和选择理由 reason。',
 '理由中用 #3 引用上次观测的第 3 号，用“第2步#3”引用指定观测。也可传 references:[{"step":2,"number":3}]。未指定新中心时，引用可将天区中心放到该目标上次记录的方位和高度。',
 '3. 在同一 /steps 路径 POST {"type":"note","text":"操作记录"} 或 {"type":"conclusion","text":"阶段性结论和证据"}。结束时 POST {"type":"final","text":"最终结论、预测及不确定性"}，随后此运行停止接收新步骤。若开局观众提前结束对局，邀请会关闭，本局运行也会停止；可继续凭 runKey 复盘。',
 'GET '+url+'/run 可读本 Agent 的状态；GET '+url+'/catalog 只重读最近一次观测。重试 POST /steps 可复用同一 Idempotency-Key 请求头。'
 ].join('\n\n');
}
