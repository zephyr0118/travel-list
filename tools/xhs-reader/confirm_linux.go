package main

// Only the operator's temporary login container has /login. The worker and MCP
// never receive this key or an authentication method. All messages on the
// private relay are encrypted before leaving the user's browser.
import (
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"net/url"
	"os"
	"regexp"
	"strings"
	"time"

	"github.com/go-rod/rod"
	inputlib "github.com/go-rod/rod/lib/input"
)

func manualStage(stage string) {
	const tmp = "/login/state.tmp"
	if os.WriteFile(tmp, []byte(stage), 0600) == nil {
		os.Rename(tmp, "/login/state")
	}
}

func officialLogin(p *rod.Page) bool {
	info, err := p.Info()
	if err != nil {
		return false
	}
	u, err := url.Parse(info.URL)
	return err == nil && u.Scheme == "https" && (u.Host == "www.rednote.com" || u.Host == "www.xiaohongshu.com") && !strings.Contains(u.Path, "error") && strings.Contains(u.Path, "login")
}

const codeFields = `() => {
 if(!['https://www.rednote.com','https://www.xiaohongshu.com'].includes(location.origin)|| !location.pathname.includes('login'))return []
 const visible=e=>{const b=e.getBoundingClientRect();return b.width>0&&b.height>0&&e.checkVisibility({visibilityProperty:true,opacityProperty:true})}
 if(!/验证码|安全码|校验码|确认码|六位数字|verification code|login code|one.time code|enter code/i.test(document.body.innerText))return []
 const fields = [...document.querySelectorAll('input')].filter(e=>visible(e)&&!e.disabled&&!e.readOnly&&document.elementFromPoint(e.getBoundingClientRect().x+2,e.getBoundingClientRect().y+3)===e&&['text','number','tel','password'].includes(e.type))
 if(fields.length===6&&fields.every(e=>e.maxLength===1))return fields
 return fields.filter(e=>e.autocomplete==='one-time-code'||/验证码|安全码|校验码|确认码|verification code|login code|enter code/i.test(e.placeholder)||e.maxLength===6)
}`

func acceptManualCode(page *rod.Page, until time.Time) string {
	if !officialLogin(page) || !page.MustEval("()=>{const n=("+codeFields+")().length;return n===1||n===6}").Bool() {
		return "verification_required"
	}
	key, err := rsa.GenerateKey(rand.Reader, 3072)
	if err != nil {
		return "unavailable"
	}
	pk, err := x509.MarshalPKIXPublicKey(&key.PublicKey)
	if err != nil {
		return "unavailable"
	}
	const pub = "/login/public"
	const msg = "/login/submission"
	if os.WriteFile(pub, []byte(base64.StdEncoding.EncodeToString(pk)), 0600) != nil {
		return "unavailable"
	}
	defer os.Remove(pub)
	defer os.Remove(msg)
	manualStage("manual_code")
	for time.Now().Before(until) && officialLogin(page) {
		time.Sleep(180 * time.Millisecond)
		if _, err := os.Stat("/login/close"); err == nil {
			return "closed"
		}
		info, err := os.Lstat(msg)
		if err != nil {
			continue
		}
		if !info.Mode().IsRegular() || info.Size() != int64(key.Size()) {
			return "invalid"
		}
		data, err := os.ReadFile(msg)
		os.Remove(msg)
		if err != nil {
			return "invalid"
		}
		code, err := rsa.DecryptOAEP(sha256.New(), rand.Reader, key, data, nil)
		if err != nil || !regexp.MustCompile("^[0-9]{6}$").Match(code) {
			return "invalid"
		}
		defer clear(code)
		if !officialLogin(page) {
			return "expired"
		}
		elems, err := page.ElementsByJS(rod.Eval(codeFields))
		if err != nil || len(elems) != 1 && len(elems) != 6 {
			return "verification_required"
		}
		for i, el := range elems {
			if !officialLogin(page) || !el.MustVisible() {
				return "verification_required"
			}
			input := code
			if len(elems) == 6 {
				input = code[i : i+1]
			}
			if err := el.Focus(); err != nil {
				return "verification_required"
			}
			for _, digit := range input {
				if err := page.Keyboard.Type(inputlib.Key(digit)); err != nil {
					return "verification_required"
				}
			}
		}
		manualStage("submitted")
		time.Sleep(650 * time.Millisecond)
		if officialLogin(page) {
			// Click only a visible foreground confirmation in the code dialog.
			// A background login button would operate on the wrong form.
			submit, err := page.Timeout(1100 * time.Millisecond).ElementByJS(rod.Eval(`() => {
        const fields=(` + codeFields + `)()
        if(!fields.length||fields.map(e=>e.value).join('').length!==6) return null
        const box=fields[0].closest('[role=dialog],form,.reds-modal')||fields[0].parentElement.parentElement.parentElement
        const labels=/^(确定|确认|登录|继续|验证|确认登录|提交|完成|下一步|Submit|Confirm|Verify|Log in)$/
        return [...box.querySelectorAll("button,[role=button]")].find(e=>{
          const r=e.getBoundingClientRect()
          return !e.disabled&&r.width>0&&e.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2))&&labels.test(e.innerText.trim())
        })||null
      }`))
			if err == nil && submit != nil && officialLogin(page) {
				submit.Timeout(1200 * time.Millisecond).MustClick()
			}
		}
		return "submitted"
	}
	return "expired"
}
