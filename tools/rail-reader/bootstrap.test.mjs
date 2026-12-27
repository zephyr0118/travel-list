import {test} from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,readFile,readdir,writeFile,utimes,rm} from 'node:fs/promises';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {bootstrap, publicCache} from './bootstrap.mjs';

const page = new URL('https://www.12306.cn/index/');
const init = new URL('https://kyfw.12306.cn/otn/leftTicket/init');
const transfer = new URL('https://kyfw.12306.cn/otn/lcQuery/init');
const path='./script/core/common/station_name_new_v1243.js';
const stations = new URL(path,page);
const js="var station_names ='"+'@zz|示例|ZZZ|shili|sl|0'.repeat(100)+"';";
const a=" var CLeftTicketUrl = 'leftTicket/queryG';";
const b=" var lc_search_url = '/lcquery/queryG';";

test('each bootstrap page retains only the single value consumed by the pinned SDK',()=>{
  for (const [url,data] of [[page,path],[init,a],[transfer,b]]) {
    const whole='<html><script src="captcha.js"></script> '+data+' <footer>private</footer></html>';
    assert.equal(bootstrap(url,whole),data);
    assert.equal(bootstrap(url,data),data);
    assert.equal(bootstrap(url,'<title>安全验证</title>'+whole),undefined);
  }
  assert.equal(bootstrap(stations,js),js);
  assert.equal(bootstrap(stations,js+'var unknown=1;'),undefined);
});

test('no itinerary, URL credentials, unexpected service or empty result enters the cache',()=>{
  for(const [url,data] of [[init,''],[init,b],[init,a.replace('queryG','check')],
    [page,'./script/core/common/../../arbitrary.js'],[new URL(init.href+'?date=2026'),a],
    [new URL('https://kyfw.12306.cn/otn/leftTicket/queryG'),a],
    [new URL('https://example.org/index/'),path],[stations,"var station_names ='';"]]) {
    assert.equal(bootstrap(url,data),undefined);
  }
});

test('private cache expiry, count, own filenames and upgrade from public HTML',async t=>{
  const root=await mkdtemp(join(tmpdir(),'along-rail-test-'));
  t.after(()=>rm(root,{recursive:true,force:true}));
  const cache=publicCache(root);
  await cache.put(page,path);
  const file=join(root,(await readdir(root))[0]);
  await writeFile(file,'<html> '+path+' <footer>private</footer>');
  assert.equal(await cache.get(page),path);
  assert.equal(await readFile(file,'utf8'),path);
  await utimes(file,new Date(0),new Date(0));
  assert.equal(await cache.get(page),undefined);
  await writeFile(join(root,'unrelated'),'kept');
  await cache.compact();
  assert.deepEqual(await readdir(root),['unrelated']);
  for(let i=1;i<=20;i++)await cache.put(new URL(stations.href.replace('1243',String(i))),js);
  await cache.compact();
  assert.equal((await readdir(root)).length,17);
});