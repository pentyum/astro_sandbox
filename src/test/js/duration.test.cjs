const {test}=require('node:test');
const assert=require('node:assert/strict');
const {readFileSync}=require('node:fs');
const {join}=require('node:path');
const vm=require('node:vm');

const clock=vm.createContext({});
vm.runInContext(readFileSync(join(__dirname,'../../main/resources/static/sky-clock.js'),'utf8'),clock);

test('benchmark times preserve milliseconds and roll over to minutes, hours and 24-hour days',()=>{
  for(const [seconds,label] of [
    [null,'—'],[0,'0 秒'],[0.0002,'不足 1 毫秒'],[0.001,'1 毫秒'],[0.375,'375 毫秒'],
    [0.9999,'1 秒'],[27.125,'27.125 秒'],[59.999,'59.999 秒'],[60,'1 分钟'],
    [900,'15 分钟'],[3600,'1 小时'],[3661,'1 小时 1 分钟 1 秒'],[86399.9999,'1 天'],
    [86400,'1 天'],[90061.125,'1 天 1 小时 1 分钟 1.125 秒'],[86401,'1 天 1 秒']
  ]){
    assert.equal(clock.formatDuration(seconds),label,String(seconds));
  }
});

test('the scheduling clock keeps total hours and truncates fractional seconds',()=>{
 for(const [seconds,display] of [[null,'—'],[0,'00:00:00'],[60003.999,'16:40:03'],[86400,'24:00:00'],[360001,'100:00:01']]){
  assert.equal(clock.formatScheduleTime(seconds),display);
 }
});
