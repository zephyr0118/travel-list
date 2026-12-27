package main

// Operator-only console entry point. This is deliberately never an MCP tool.
// The temporary file must live in a dedicated tmpfs, outside the profile.
import (
	"bytes"
	"context"
	"encoding/base64"
	"fmt"
	"github.com/go-rod/rod"
	"github.com/go-rod/rod/lib/launcher"
	"image"
	_ "image/jpeg"
	"image/png"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"
)

func init() {
	manualLogin = func() (out string) {
		out = "login_unavailable"
		defer func() { manualStage(out) }()
		if os.Getenv("ALONG_MANUAL_LOGIN") == "yes" {
			manualStage("waiting")
			deadline := time.Now().Add(9 * time.Minute)
			for {
				if _, e := os.Stat("/login/start"); e == nil {
					os.Remove("/login/start")
					break
				}
				if _, e := os.Stat("/login/close"); e == nil || time.Now().After(deadline) {
					return "closed"
				}
				time.Sleep(time.Second)
			}
			manualStage("opening")
		}
		defer func() { recover() }()
		bin, profile := os.Getenv("ALONG_BROWSER"), os.Getenv("ALONG_READER_HOME")
		if !filepath.IsAbs(bin) || !filepath.IsAbs(profile) || filepath.Base(profile) != "along-note-profile" {
			return
		}
		l := launcher.New().Bin(bin).UserDataDir(profile).Headless(true).NoSandbox(false)
		stop := restrictBrowser(l)
		defer stop()
		u, err := l.Launch()
		if err != nil {
			return "browser_busy"
		}
		b := rod.New().ControlURL(u).MustConnect()
		defer func() { b.Close(); time.Sleep(2 * time.Second) }()
		page := b.MustPage("about:blank")
		defer page.Close()
		c, cancel := context.WithTimeout(context.Background(), 26*time.Second)
		defer cancel()
		// The official international site has a dedicated login page. Its
		// public /explore page may redirect unauthenticated users to an error.
		p := page.Context(c)
		p.MustNavigate("https://www.rednote.com/zh/login")
		p.MustElementR("body *", "^使用手机号或扫码登录$").MustClick()
		if os.Getenv("ALONG_LOGIN_METHOD") == "sms-cn" {
			return smsLogin(page)
		}
		p.MustElementR("button", "^二维码$").MustClick()
		qr := p.MustElement("img.qrcode-img").MustWaitVisible()
		time.Sleep(900 * time.Millisecond)
		if !qr.MustVisible() {
			return
		}
		u0, err := url.Parse(p.MustInfo().URL)
		if err != nil || u0.Scheme != "https" || u0.Host != "www.rednote.com" || u0.Path != "/zh/login" {
			return
		}
		src := qr.MustProperty("src").Str()
		if len(src) > 500000 {
			return
		}
		label, b64, ok := strings.Cut(src, ",")
		if !ok || (label != "data:image/png;base64" && label != "data:image/jpeg;base64") {
			return
		}
		data, err := base64.StdEncoding.DecodeString(b64)
		if err != nil {
			return
		}
		cfg, _, err := image.DecodeConfig(bytes.NewReader(data))
		if err != nil || cfg.Width > 1280 || cfg.Height > 1280 || cfg.Width < 64 || cfg.Height < 64 {
			return
		}
		if os.Getenv("ALONG_MANUAL_LOGIN") == "check" {
			return "qr_available"
		}
		img, _, err := image.Decode(bytes.NewReader(data))
		if err != nil {
			return
		}
		const path = "/login/pending.png"
		f, err := os.OpenFile(path+".tmp", os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
		if err != nil {
			return
		}
		defer os.Remove(path + ".tmp")
		err = png.Encode(f, img)
		closeErr := f.Close()
		if err != nil || closeErr != nil || os.Rename(path+".tmp", path) != nil {
			return
		}
		defer os.Remove(path)
		fmt.Println("awaiting_scan")
		manualStage("visible")
		last := "visible"
		used := false
		scanned := false
		wait, finish := context.WithTimeout(context.Background(), 600*time.Second)
		defer finish()
		poll := time.NewTicker(380 * time.Millisecond)
		defer poll.Stop()
		for wait.Err() == nil {
			select {
			case <-wait.Done():
				return "expired"
			case <-poll.C:
			}
			if _, e := os.Stat("/login/close"); e == nil {
				return "closed"
			}
			current, err := url.Parse(page.MustInfo().URL)
			if err != nil || current.Scheme != "https" || (current.Host != "www.rednote.com" && current.Host != "www.xiaohongshu.com") {
				continue
			}
			// Only emit state enums. Never relay login text, account data or a browser URL.
			if !strings.Contains(current.Path, "login") && !strings.Contains(current.Path, "error") {
				// A callback can pass through either of the two official origins.
				// Confirm a stable page before releasing the persistent browser profile.
				time.Sleep(4 * time.Second)
				after, err := url.Parse(page.MustInfo().URL)
				if err != nil || strings.Contains(after.Path, "login") {
					continue
				}
				if after.Scheme != "https" || (after.Host != "www.rednote.com" && after.Host != "www.xiaohongshu.com") {
					continue
				}
				if page.MustEval(`()=>!!document.querySelector("a[href*='/login']")||/Log in to explore|登录后查看/.test(document.body.innerText)`).Bool() {
					return "incomplete"
				}
				return "callback"
			}
			if strings.Contains(current.Path, "error") {
				return "verification_required"
			}
			codeCheck, err := page.Eval("()=>{const n=(" + codeFields + ")().length;return n===1||n===6}")
			if err != nil {
				continue
			}
			if strings.Contains(current.Path, "login") && (scanned || current.Host == "www.xiaohongshu.com") && !used && codeCheck.Value.Bool() {
				os.Remove(path)
				used = true
				fmt.Println("stage", "manual_code")
				code := acceptManualCode(page, time.Now().Add(58*time.Second))
				if code != "submitted" {
					return code
				}
				last = code
				continue
			}
			state, failure := page.Eval(`() => {
			 const visible=e=>e.getBoundingClientRect().width>0 && e.checkVisibility({visibilityProperty:true,opacityProperty:true})
			 const buttons=[...document.querySelectorAll('button,[role=button]')].filter(visible)
			 const prompt=[...document.querySelectorAll('[role=dialog],.reds-alert,.reds-modal,.reds-toast,.xhs-login-panels,.qrcode-box')].filter(visible).map(e=>e.innerText).join(' ')
			 const status=document.body.innerText
			 if(/验证码.{0,8}(错误|失效|过期|不正确|无效)|请重新获取验证码/.test(status))return 'code_rejected'
     if(/安全验证|滑动验证|安全校验|captcha|verify your identity/i.test(prompt))return 'verification_required'
     if(/请输入.{0,12}(验证码|数字)|验证身份|验证码已发送|验证码登录确认|输入手机.{0,18}(验证|数字)|verification required/i.test(status))return 'additional_check'
			 if(/无法登录|暂不支持|账号异常|暂不可用|该地区|受限制|账号.*风险|禁止登录|限制登录|不支持登录|登录失败|版本过低|无法为你|系统升级|登录受限/.test(status))return 'unavailable'
			 if(/二维码已失效|二维码已过期|点击刷新|二维码失效/.test(status))return 'code_stale'
			 if(buttons.some(e=>/^(同意并登录|确认登录|同意并继续)$/.test(e.innerText.trim())))return 'confirm'
			 if(/已扫码|扫码成功|请在手机|手机上确|扫码完成|已扫描|请在小红书/.test(status))return 'scanned'
			 const q=document.querySelector("img.qrcode-img")
     if(q&&visible(q)){const b=q.getBoundingClientRect();if(document.elementFromPoint(b.x+b.width/2,b.y+b.height/2)===q)return 'visible'}
			 if(document.querySelector("a[href*='/login']"))return 'signed_out'
			 if(document.querySelector("input.search-input"))return 'search'
			 return 'pending'
			}`)
			if failure == nil {
				step := state.Value.Str()
				if step != last {
					if step == "scanned" {
						scanned = true
					}
					if scanned && step == "visible" {
						step = "scanned"
					}
					if used && step == "scanned" {
						step = "submitted"
					}
					if step == last {
						continue
					}
					manualStage(step)
					fmt.Println("stage", step)
					last = step
				}
				if step == "scanned" || step == "confirm" || step == "manual_code" {
					os.Remove(path)
				}
				if step == "code_rejected" {
					return "code_rejected"
				}
				if step == "verification_required" {
					return "verification_required"
				}
				if step == "code_stale" {
					return "code_stale"
				}
				if step == "confirm" && os.Getenv("ALONG_TERMS_ACK") == "ZXXY20251205003+ZXXY20251205002" {
					if yes, button, err := page.HasR("button", "^(同意并登录|确认登录|同意并继续)$"); err == nil && yes && button.MustVisible() {
						button.MustClick()
						time.Sleep(3 * time.Second)
					}
				}
			}
		}
		return "expired"
	}
}
