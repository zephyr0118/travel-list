package main

// A short-lived, interactive operations console. No access from the MCP
// server. One explicit click, one SMS to an existing +86 account, no retries.
import (
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"github.com/go-rod/rod"
	inputlib "github.com/go-rod/rod/lib/input"
	"net/url"
	"os"
	"regexp"
	"strings"
	"time"
)

func smsStep(key *rsa.PrivateKey, stage string, valid *regexp.Regexp, wait time.Duration) ([]byte, string) {
	manualStage(stage)
	end := time.Now().Add(wait)
	file := "/login/" + stage + ".sealed"
	defer os.Remove(file)
	for time.Now().Before(end) {
		if _, err := os.Stat("/login/close"); err == nil {
			return nil, "closed"
		}
		fi, err := os.Lstat(file)
		if err != nil {
			time.Sleep(170 * time.Millisecond)
			continue
		}
		if !fi.Mode().IsRegular() || fi.Size() != int64(key.Size()) {
			return nil, "invalid"
		}
		blob, err := os.ReadFile(file)
		if err != nil {
			return nil, "invalid"
		}
		data, err := rsa.DecryptOAEP(sha256.New(), rand.Reader, key, blob, []byte(stage))
		if err != nil || !valid.Match(data) {
			clear(data)
			return nil, "invalid"
		}
		return data, ""
	}
	return nil, "expired"
}

const onTop = `e=>{
 if(!e||!e.checkVisibility({visibilityProperty:true,opacityProperty:true})||e.disabled)return false
 const b=e.getBoundingClientRect()
 return b.width>0&&b.height>0&&e.contains(document.elementFromPoint(b.x+b.width/2,b.y+b.height/2))
}`
const cnForm = `()=>{
 const visible=` + onTop + `
 if(location.origin!=="https://www.rednote.com"||location.pathname!=="/zh/login")return false
 const fields=[...document.querySelectorAll('input')].filter(visible)
 const cn=[...document.querySelectorAll('span')].filter(e=>visible(e)&&e.innerText.trim()==='+86')
 return cn.length===1 && fields.length===2 && fields[0].placeholder==='请输入手机号'&&fields[1].placeholder==='输入验证码'
}`

func enterSMS(page *rod.Page, field string, data []byte) bool {
	defer clear(data)
	if !officialLogin(page) || !page.MustEval(cnForm).Bool() {
		return false
	}
	el := page.Timeout(2 * time.Second).MustElement("input[placeholder='" + field + "']")
	if el.MustProperty("value").Str() != "" {
		return false
	}
	el.MustClick()
	for _, c := range data {
		if page.Keyboard.Type(inputlib.Key(c)) != nil {
			return false
		}
	}
	return el.MustEval("function(){return this.value.replace(/[^0-9]/g,'').length}").Int() == len(data)
}

const smsResult = `() => {
 const visible=` + onTop + `
 const s=document.body?.innerText || ''
 const extra=[...document.querySelectorAll('[role=dialog],.reds-alert,.reds-toast,.reds-modal')].filter(visible).map(e=>e.innerText).join(' ')
 if(/滑动验证|完成安全验证|验证身份|安全校验|图形验证|请拖动|captcha|完成以下验证/i.test(s))return 'verification_required'
 if(/操作频繁|上限|请稍后|太频繁|受限|风险|账号异常|系统繁忙|请求频繁|次数过多|超限|频繁操作/.test(s))return 'restricted'
 if(/手机号.{0,9}(有误|无效|非法|未注册|不存在|不正确)|暂不支持|不可用|未注册|不支持此/.test(s))return 'unsupported'
 if(/验证码.{0,8}(失效|错误|过期|无效|不正确)|请重新获取验证码/.test(s))return 'code_rejected'
 if(/发送失败|网络异常|加载失败|登录失败|登录异常|出错/.test(s))return 'unavailable'
 if(/同意并登录|同意并继续/.test(extra))return 'terms'
 if(/验证码已发送|发送成功|重新发送|重新获取|[0-9]{1,2} ?[s秒]/.test(s))return 'sent'
 return ''
}`

func agree(page *rod.Page) bool {
	if !officialLogin(page) {
		return false
	}
	b, err := page.Timeout(1200 * time.Millisecond).ElementByJS(rod.Eval(`() => {
   const visible=` + onTop + `
   return [...document.querySelectorAll('button,[role=button]')].find(e=>visible(e)&& /^(同意并登录|同意并继续)$/.test(e.innerText.trim()))||null
 }`))
	if err != nil || b == nil {
		return false
	}
	b.MustClick()
	return true
}

func smsLogin(page *rod.Page) string {
	cur, err := url.Parse(page.MustInfo().URL)
	if err != nil || cur.Scheme != "https" || cur.Host != "www.rednote.com" || cur.Path != "/zh/login" {
		return "form_unavailable"
	}
	p := page.Timeout(17 * time.Second)
	_, err = p.Element("input[placeholder='请输入手机号']")
	if err != nil {
		return "form_unavailable"
	}
	time.Sleep(900 * time.Millisecond)
	if !p.MustEval(cnForm).Bool() {
		el, err := p.Timeout(4 * time.Second).ElementByJS(rod.Eval(`() => {
    const visible=` + onTop + `
    return [...document.querySelectorAll("span")].find(e=>visible(e)&&/^[+]?[0-9]{1,4}$/.test(e.innerText.trim())&&(e.className.includes("select")||e.innerText.trim()==="+81"))||null
   }`))
		if err != nil || el == nil {
			return "region_unavailable"
		}
		el.MustClick()
		cn, err := p.Timeout(5*time.Second).ElementR("span,li", "^[+]86$")
		if err != nil {
			return "region_unavailable"
		}
		cn.MustClick()
	}
	ok := false
	for i := 0; i < 24; i++ {
		time.Sleep(250 * time.Millisecond)
		if p.MustEval(cnForm).Bool() {
			time.Sleep(500 * time.Millisecond)
			if p.MustEval(cnForm).Bool() {
				ok = true
				break
			}
		}
	}
	if !ok {
		return "region_unavailable"
	}
	if os.Getenv("ALONG_MANUAL_LOGIN") == "check" {
		return "sms_available"
	}
	key, err := rsa.GenerateKey(rand.Reader, 3072)
	if err != nil {
		return "unavailable"
	}
	blob, err := x509.MarshalPKIXPublicKey(&key.PublicKey)
	if err != nil {
		return "unavailable"
	}
	if os.WriteFile("/login/public", []byte(base64.StdEncoding.EncodeToString(blob)), 0600) != nil {
		return "unavailable"
	}
	defer os.Remove("/login/public")
	phone, bad := smsStep(key, "mobile", regexp.MustCompile("^1[3-9][0-9]{9}$"), 6*time.Minute)
	if bad != "" {
		return bad
	}
	// The request from the local console is the operator's explicit consent.
	if !enterSMS(page, "请输入手机号", phone) {
		return "invalid"
	}
	if !page.MustEval(cnForm).Bool() {
		return "unsupported"
	}
	btn := page.Timeout(1800*time.Millisecond).MustElementR("span", "^获取验证码$")
	if !btn.MustEval("function(){return (" + onTop + ")(this)}").Bool() {
		return "unavailable"
	}
	start := time.Now()
	btn.MustClick()
	manualStage("requested")
	for time.Since(start) < 9*time.Second {
		time.Sleep(200 * time.Millisecond)
		if !officialLogin(page) {
			return "verification_required"
		}
		state := page.MustEval(smsResult).Str()
		if state == "sent" {
			break
		}
		if state == "terms" && agree(page) {
			continue
		}
		if state != "" {
			return state
		}
	}
	if !page.MustEval(cnForm).Bool() {
		return "verification_required"
	}
	code, bad := smsStep(key, "sms", regexp.MustCompile("^[0-9]{6}$"), time.Until(start.Add(58*time.Second)))
	if bad != "" {
		return bad
	}
	if !enterSMS(page, "输入验证码", code) {
		return "invalid"
	}
	if !page.MustEval(cnForm).Bool() {
		return "verification_required"
	}
	send := page.Timeout(2*time.Second).MustElementR("button", "^登录$")
	if !send.MustEval("function(){return (" + onTop + ")(this)}").Bool() {
		return "unavailable"
	}
	send.MustClick()
	manualStage("submitted")
	approved := false
	for i := 0; i < 112; i++ {
		time.Sleep(310 * time.Millisecond)
		info, err := page.Info()
		if err != nil {
			continue
		}
		site, err := url.Parse(info.URL)
		if err != nil || site.Scheme != "https" || site.Host != "www.rednote.com" && site.Host != "www.xiaohongshu.com" {
			return "verification_required"
		}
		if strings.Contains(site.Path, "error") {
			return "incomplete"
		}
		if !strings.Contains(site.Path, "login") {
			time.Sleep(3500 * time.Millisecond)
			if officialLogin(page) || page.MustEval(`()=>!!document.querySelector("a[href*='/login']")||/Log in to explore|登录后查看/.test(document.body.innerText)`).Bool() {
				return "incomplete"
			}
			return "callback"
		}
		state, err := page.Eval(smsResult)
		if err != nil {
			continue
		}
		response := state.Value.Str()
		if response == "terms" {
			if approved || !agree(page) {
				return "verification_required"
			}
			approved = true
			time.Sleep(1200 * time.Millisecond)
			continue
		}
		if response != "" && response != "sent" {
			return response
		}
	}
	return "incomplete"
}
