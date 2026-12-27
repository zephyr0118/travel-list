// Preload before the pinned 12306-mcp module. It has four boot-time GETs,
// even for local station lookups. The isolated public bootstrap cache
// lives in the systemd CacheDirectory and expires after six hours.
import { publicCache } from './bootstrap.mjs';
import { lookup } from 'node:dns/promises';
import { Agent } from 'node:https';
import { BlockList } from 'node:net';
import { createRequire } from 'node:module';
import { pathToFileURL } from 'node:url';

const require = createRequire(import.meta.url);
const base = './node_modules/12306-mcp/build/index.js';
const moduleRequire = createRequire(new URL(base, import.meta.url));
const { default: axios } = await import(pathToFileURL(
  moduleRequire.resolve('axios/package.json').replace(/package\.json$/, 'index.js')).href);
const blocked = new BlockList();
for (const [addr, prefix] of [['0.0.0.0',8],['10.0.0.0',8],['100.64.0.0',10],
  ['127.0.0.0',8],['169.254.0.0',16],['172.16.0.0',12],['192.0.0.0',24],
  ['192.0.2.0',24],['192.88.99.0',24],['192.168.0.0',16],['198.18.0.0',15],
  ['198.51.100.0',24],['203.0.113.0',24],['224.0.0.0',3]]) {
  blocked.addSubnet(addr,prefix);
}

let left = 6;
const deny = () => { throw new Error('unavailable'); };
const allow = new Map([
  ['www.12306.cn', /^\/(?:index\/|(?:index\/)?script\/core\/common\/station_name[0-9A-Za-z_.-]*\.js)$/],
  ['kyfw.12306.cn', /^\/otn\/(?:lcQuery\/init|leftTicket\/(?:init|query[A-Za-z0-9]*))$/],
]);
const cache = publicCache(process.env.ALONG_RAIL_CACHE);
if (cache.compact) await cache.compact().catch(()=>{});
async function pinned(host) {
  const addresses = await lookup(host,{family:4,all:true});
  if (!addresses.length || addresses.some(v => blocked.check(v.address))) deny();
  return new Agent({keepAlive:false, family:4,
    lookup:(name,opts,fn) => name !== host ? fn(new Error('unavailable')) :
      opts.all ? fn(null,addresses.slice(0,1)) : fn(null,addresses[0].address,4)});
}
const adapter=axios.getAdapter('http');
axios.interceptors.request.use(async config => {
  const u = new URL(config.url);
  if (u.protocol !== 'https:' || u.port || u.username || u.password || u.hash ||
      !allow.get(u.hostname)?.test(u.pathname) || config.method !== 'get') deny();
  config.timeout=3800;
  config.maxRedirects=0;
  config.maxContentLength=3*1024*1024;
  config.proxy=false;
  config.adapter=async c=>{
    const eligible = !u.search && !c.alongSession && !u.pathname.includes('/query') &&
      (!c.params || !new URLSearchParams(c.params).toString());
    if (eligible && cache.get) {
      const data=await cache.get(u).catch(()=>null);
      if (data) return {status:200,statusText:'OK',config:c,headers:{},data};
    }
    if (--left < 0) deny();
    c.httpsAgent=await pinned(u.hostname);
    const res=await adapter(c);
    if (eligible && cache.put && res.status===200) await cache.put(u,res.data).catch(()=>{});
    return res;
  };
  return config;
});
// This SDK uses fetch only to acquire its own anonymous transit session.
globalThis.fetch = async url => {
  if(url!=='https://kyfw.12306.cn/otn/leftTicket/init')deny();
  const res=await axios.get(url,{alongSession:true});
  return {headers:{getSetCookie:()=>res.headers['set-cookie'] || []}};
};
console.error=()=>{};
process.on('uncaughtException',()=>process.exit(1));
process.on('unhandledRejection',()=>process.exit(1));
if(process.argv.length!==2 || require('./node_modules/12306-mcp/package.json').version!=='0.3.11')deny();
await import(base);
