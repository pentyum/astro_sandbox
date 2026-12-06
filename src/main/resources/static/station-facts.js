function describeStation(body, scene, world) {
 if (!body || !scene) return null;
 const number = (value, digits = 6) => Number.isFinite(value)
  ? value.toLocaleString('zh-CN', {maximumSignificantDigits: digits}) : '—';
 const days = value => value < 2 ? number(value * 24) + ' 小时' : number(value, 7) + ' 天';
 const moon = body.kind === 'moon', star = body.kind === 'star';
 const distance = km => moon ? number(km) + ' km' : number(km / 149597870.7) + ' AU';
 const facts = scene.stationFacts, orbit = body.orbit;
 const physical = [
  ['平均半径', number(body.radiusKm) + ' km'],
  ['质量', number(body.massEarth) + ' M⊕']
 ];
 if (!star) {
  const {aKm:a,bKm:b,cKm:c}=body.shape ?? {aKm:body.radiusKm,bKm:body.radiusKm,cKm:body.radiusKm};
  physical.push(['参考形状',a===c?'球体':a===b?'旋转扁椭球':'三轴椭球'],
   ['赤道长半轴 a',number(a,8)+' km'],['赤道短半轴 b',number(b,8)+' km'],['极半轴 c',number(c,8)+' km'],
   ['极扁率 (a−c)/a',number(100*(a-c)/a,6)+'%'],['赤道扁率 (a−b)/a',number(100*(a-b)/a,6)+'%']);
 }
 if (facts) physical.push(
  ['平均密度', number(facts.densityGcm3, 4) + ' g/cm³'],
  ['表面引力', number(facts.gravityMs2, 4) + ' m/s²'],
  ['逃逸速度', number(facts.escapeKms, 4) + ' km/s'],
  ['几何 / Bond 反照率', number(body.albedo, 3) + ' / ' + number(body.bond, 3)]
 );
 const groups = [{title: '物理性质', rows: physical}];
 if (orbit) {
  const centre = facts?.orbitCentre ?? (body.parent === 'bary' ? '恒星系质心' : world.bodies.find(b => b.key === body.parent)?.name);
  groups.push({title: '轨道', rows: [
   ['绕转中心', centre || '—'], ['轨道半长轴', distance(orbit.aKm)],
   ['离心率', number(orbit.e, 5)], ['公转周期', days(orbit.periodDays)],
   ['近心距', distance(orbit.aKm * (1 - orbit.e))], ['远心距', distance(orbit.aKm * (1 + orbit.e))]
  ]});
 }
 if (facts) {
  groups.push({title: '自转与历法', rows: [
   ['黄赤交角', number(facts.obliquityDeg, 5) + '°'], ['自转方向', facts.spinDirection],
   ['自转周期', days(Math.abs(body.spin.days))],
   ['平太阳日', facts.meanSolarDayDays == null ? facts.solarDayStatus : days(facts.meanSolarDayDays)],
   ['恒星年', days(facts.siderealYearDays)],
   ['回归年', facts.tropicalYearDays == null ? facts.seasonalStatus : days(facts.tropicalYearDays)]
  ]});
 } else if (body.spin) {
  physical.push(['自转周期', days(Math.abs(body.spin.days))]);
 }
 return {
  name: body.name, system: world.title, kind: star ? '恒星' : moon ? '卫星' : '行星', groups,
  readings: star
   ? [['有效温度', Math.round(body.tempK), 'K'], ['光度', number(body.luminosity, 4), 'L☉']]
   : [['平衡温度', Math.round(scene.equilibriumK), 'K'], ['表温估计', Math.round(scene.surfaceEstimateK), 'K']],
  temperatureNote: star ? '' : '全球平均辐射平衡，表温含设定的温室增温。' +
   (body.massEarth > 40 ? '气态巨行星站点取参考云顶半径。' : ''),
  calendarNote: facts ? '1 天为 86,400 秒，M⊕ 为地球质量。年和黄赤交角以' + facts.yearCarrier + '绕' +
   facts.yearCentre + '的轨道为准，回归年按当前春分点漂移率估算。' +
   (facts.multipleStars ? '多星系统的平太阳日采用该年轨道的平均太阳。' : '') : ''
 };
}
