// Retain only the public fields read by 12306-mcp@0.3.11. Trip queries,
// personal sessions, response headers and raw HTML are never persisted.
import { readdir, lstat, readFile, writeFile, rename, unlink, utimes } from 'node:fs/promises';
import { createHash } from 'node:crypto';
import { join } from 'node:path';

const maxAge = 6 * 3600_000;
const maxBytes = 3 * 1024 * 1024;
export function bootstrap(u, data) {
  // Static public pages also import a captcha script. An actual challenge
  // or restricted page must not seed a future lookup.
  if (u.protocol!=='https:' || u.username || u.password || u.port || u.search || u.hash ||
      typeof data !== 'string' || !data || Buffer.byteLength(data)>maxBytes ||
      /访问受限|异常访问|操作过于频繁|请完成验证|访问验证|access denied|<title[^>]*>[^<]*(?:captcha|验证码|安全验证)/i.test(data)) return;
  if (u.hostname === 'www.12306.cn') {
    if (u.pathname === '/index/') {
      const m = data.match(/(?:^|[."'=\s])((?:\/script\/core\/common\/station_name)[a-zA-Z0-9_.-]{1,74}\.js)(?=["'\s?]|$)/);
      if (m) return '.'+m[1];
    }
    if (/^\/(?:index\/)?script\/core\/common\/station_name[a-zA-Z0-9_.-]{1,74}\.js$/.test(u.pathname) &&
        /^var station_names ='[^'\r\n<>]+';\s*$/.test(data) && data.length>500 &&
        /@[^|]+\|[^|]+\|[A-Z]{3}\|/.test(data)) return data.trimEnd();
  } else if (u.hostname === 'kyfw.12306.cn') {
    if (u.pathname === '/otn/leftTicket/init') {
      const m = data.match(/ var CLeftTicketUrl = '(leftTicket\/query[A-Za-z0-9]{0,10})'/);
      if (m) return " var CLeftTicketUrl = '"+m[1]+"';";
    }
    if (u.pathname === '/otn/lcQuery/init') {
      const m = data.match(/ var lc_search_url = '(\/lcquery\/query[A-Za-z0-9]{0,10})'/i);
      if (m) return " var lc_search_url = '"+m[1]+"';";
    }
  }
}

export function publicCache(root) {
  if (!root) return {};
  const key = u => join(root,createHash('sha256').update(u.origin+u.pathname).digest('hex'));
  async function compact() {
    // This is the systemd unit's dedicated private cache directory. Do not
    // follow any link or touch anything outside the exact cache filename set.
    const files=[];
    for (const name of await readdir(root)) {
      if (!/^[0-9a-f]{64}(?:\.\d+)?$/.test(name)) continue;
      const path=join(root,name);
      const info=await lstat(path).catch(()=>null);
      if (!info?.isFile() || info.nlink!==1) continue;
      const age=Date.now()-info.mtimeMs;
      if (age<0 || age>=maxAge || name.includes('.') && age>60_000 || info.size>maxBytes) {
        await unlink(path).catch(()=>{});
      } else if (!name.includes('.')) files.push({path,time:info.mtimeMs});
    }
    for (const {path} of files.sort((a,b)=>b.time-a.time).slice(16)) await unlink(path).catch(()=>{});
  }
  async function put(u,data) {
    const value=bootstrap(u,data);
    if (!value) return;
    const path=key(u), tmp=path+'.'+process.pid;
    await writeFile(tmp,value,{mode:0o600,flag:'wx'});
    await rename(tmp,path);
  }
  async function get(u) {
    const path=key(u), info=await lstat(path);
    const age=Date.now()-info.mtimeMs;
    if (!info.isFile() || info.nlink!==1 || info.size>maxBytes || age<0 || age>=maxAge) return;
    const raw=await readFile(path,'utf8'), data=bootstrap(u,raw);
    // Earlier builds retained entire bootstrap pages. Replace them on the
    // next legitimate read, keeping only the public part and the original TTL.
    if (data && data!==raw) {
      await put(u,data);
      await utimes(path,info.atime,info.mtime).catch(()=>{});
    }
    return data;
  }
  return {compact,get,put};
}
