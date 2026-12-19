// 由已登录隔离真实服务的 CDP 页面适配器调用，接口与本轮浏览器证据保持一致。
import assert from 'node:assert/strict';

export async function verifyEarlyQuality(d, traffic) {
 await d.nav('/admin/catalog');
 await d.fill('input[type=search]','yehang');await d.click('搜索');
 const origin=await d.ev(()=>location.origin);
 await d.cmd('Network.emulateNetworkConditionsByRule',{offline:false,matchedNetworkConditions:['availability','copies'].map(s=>({urlPattern:origin+'/v1/admin/catalog/tracks/*/'+s,latency:700,downloadThroughput:-1,uploadThroughput:-1}))});
 await d.wait(()=>{const r=[...document.querySelectorAll('tr')].find(x=>x.innerText.includes('夜航'));const b=r?.querySelector('button');if(!b)return false;b.click();return true});
 await d.click('aac_128');
 await new Promise(r=>setTimeout(r,1600));
 const actual=await d.ev(()=>{const a=document.querySelector('audio');const selected=[...document.querySelectorAll('[role=dialog] button')].find(b=>b.textContent.trim()==='aac_128');return {requestedHighlight:selected?.className.includes('text-white'),actual:new URL(a?.currentSrc||location.href).searchParams.get('quality')}});
 assert.equal(actual.requestedHighlight,true);
 assert.equal(actual.actual,'aac_128');
 assert.ok(traffic.some(x=>x.quality==='aac_128'&&x.status===206));
 const retryStart = traffic.length;
 await d.cmd('Network.emulateNetworkConditionsByRule', {offline:false, matchedNetworkConditions:[]});
 await d.click('探测 / 重试');
 await d.wait(()=>document.querySelector('audio')?.currentSrc.includes('aac_128'));
 await d.wait(()=>document.querySelector('audio')?.readyState >= 1);
 assert.ok(traffic.slice(retryStart).some(x=>x.quality==='aac_128'&&x.status===206));
 await d.snap('v20-quality-fixed');


}
