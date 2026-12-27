package main

import (
	"context"
	"github.com/go-rod/rod"
	"net/url"
	"strings"
	"time"
)

// A specific note can be publicly visible while the home feed requires
// login. Read only visible text from that exact note. Honor interstitials,
// the logged-out view and deletions, without retrying a challenge.
func init() {
	visibleShare = func(ctx context.Context, p *rod.Page, raw string) result {
		noteID, token, err := selectedNote(ctx, raw, nextHop)
		if err != nil {
			noteID = publicID(raw)
			if noteID == "" {
				return result{Status: "link_unavailable"}
			}
		}
		target := "https://www.xiaohongshu.com/explore/" + noteID
		if token != "" {
			target += "?xsec_token=" + url.QueryEscape(token)
		}
		p = p.Context(ctx).Timeout(14 * time.Second)
		if p.Navigate(target) != nil || p.WaitLoad() != nil {
			return result{Status: "source_unavailable"}
		}
		for count := 0; count < 10; count++ {
			response, err := p.Eval(`(id)=>{
                const visible=n=>n && n.getBoundingClientRect().width>0 && n.getBoundingClientRect().height>0 &&
                    getComputedStyle(n).visibility==='visible' && getComputedStyle(n).opacity!=='0';
                const screen=document.body?.innerText||'';
                if(/安全验证|请完成验证|访问受限|操作过于频繁|验证后继续|异常访问|验证码|CAPTCHA/i.test(screen))
                    return {state:'verification_required'};
                if(/登录后|扫码登录|Log in to|Sign in to/i.test(screen) ||
                  [...document.querySelectorAll('[role="dialog"],.login-container,.login-modal')].some(visible))
                    return {state:'login_required'};
                if(!['www.xiaohongshu.com','www.rednote.com'].includes(location.hostname) ||
                    !['/explore/'+id,'/discovery/item/'+id].includes(location.pathname.replace(/\/$/,'')))
                    return {state:'link_unavailable'};
                const viewText=selectors=>{
                    const node=[...document.querySelectorAll(selectors)].find(visible);
                    return (node?.innerText||'').trim().slice(0,1500)
                };
                const title=viewText('#detail-title,.note-content .title');
                const text=viewText('#detail-desc,.note-content .desc');
                if(!text)return {};
                return {state:'ready',title,text};
             }`, noteID)
			if err != nil {
				return result{Status: "source_unavailable"}
			}
			switch state := response.Value.Get("state").Str(); state {
			case "ready":
				return result{Status: state, Items: []item{{ID: noteID,
					Title: strings.TrimSpace(response.Value.Get("title").Str()),
					Text:  strings.TrimSpace(response.Value.Get("text").Str())}}}
			case "verification_required", "login_required", "link_unavailable":
				return result{Status: state}
			}
			select {
			case <-ctx.Done():
				return result{Status: "cancelled"}
			case <-time.After(350 * time.Millisecond):
			}
		}
		return result{Status: "link_unavailable"}
	}
}
