// Read-only stdio front end for xpzouying/xiaohongshu-mcp v2.8.1.
// Use the upstream read actions, without its HTTP routes or cookie export.
package main

import (
	"context"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"

	"github.com/go-rod/rod"
	"github.com/go-rod/rod/lib/launcher"
	"github.com/modelcontextprotocol/go-sdk/mcp"
	"github.com/sirupsen/logrus"
	xhs "github.com/xpzouying/xiaohongshu-mcp/xiaohongshu"
)

var compareTool = func(s *mcp.Server) {}
var visibleShare func(context.Context, *rod.Page, string) result

var restrictBrowser = func(l *launcher.Launcher) func() { return func() {} }

type empty struct{}
type query struct {
	Keyword string `json:"keyword"`
}
type selection struct {
	ID  string `json:"feed_id,omitempty"`
	URL string `json:"share_url,omitempty"`
}
type item struct {
	ID    string `json:"id"`
	Title string `json:"title"`
	Text  string `json:"text,omitempty"`
	Date  int64  `json:"published,omitempty"`
}
type result struct {
	Status string `json:"status"`
	Items  []item `json:"items,omitempty"`
}

var id = regexp.MustCompile("^[a-fA-F0-9]{24}$")
var keyword = regexp.MustCompile("^[\\pL\\pN ·，、-]{2,48}$")

type reader struct {
	mu       sync.Mutex
	browser  *rod.Browser
	shutdown func()
	selected map[string]string
	last     time.Time
}

func (r *reader) run(ctx context.Context, action string, arg string) (out result) {
	r.mu.Lock()
	defer r.mu.Unlock()
	defer func() {
		if recover() != nil {
			out = result{Status: "unavailable"}
		}
	}()
	if err := ctx.Err(); err != nil {
		return result{Status: "cancelled"}
	}
	if time.Since(r.last) < 4*time.Second {
		return result{Status: "slow_down"}
	}
	if action == "detail" && (!id.MatchString(arg) || r.selected[arg] == "") {
		return result{Status: "not_selected"}
	}
	if action == "search" && !keyword.MatchString(arg) {
		return result{Status: "invalid_keyword"}
	}
	r.last = time.Now()
	if r.browser == nil {
		bin := os.Getenv("ALONG_BROWSER")
		profile := os.Getenv("ALONG_READER_HOME")
		if !filepath.IsAbs(profile) || !filepath.IsAbs(bin) || filepath.Base(profile) != "along-note-profile" {
			return result{Status: "not_configured"}
		}
		l := launcher.New().Bin(bin).UserDataDir(profile).Headless(true).NoSandbox(false)
		r.shutdown = restrictBrowser(l)
		u, err := l.Launch()
		if err != nil {
			r.shutdown()
			return result{Status: "browser_busy"}
		}
		r.browser = rod.New().ControlURL(u).MustConnect()
	}
	p := r.browser.MustPage("about:blank")
	defer p.Close()
	ctx, cancel := context.WithTimeout(ctx, 65*time.Second)
	defer cancel()
	if action == "share" && visibleShare != nil {
		return visibleShare(ctx, p, arg)
	}
	signed, err := xhs.NewLogin(p).CheckLoginStatus(ctx)
	if err != nil || !signed {
		r.selected = nil
		return result{Status: "login_required"}
	}
	out.Status = "ready"
	switch action {
	case "search":
		hits, err := xhs.NewSearchAction(p).Search(ctx, arg)
		if err != nil {
			return result{Status: "source_unavailable"}
		}
		r.selected = map[string]string{}
		for _, hit := range hits {
			if len(out.Items) >= 6 {
				break
			}
			if !id.MatchString(hit.ID) || hit.XsecToken == "" || strings.ContainsAny(hit.XsecToken, "?#&\r\n") {
				continue
			}
			r.selected[hit.ID] = hit.XsecToken
			out.Items = append(out.Items, item{ID: hit.ID, Title: hit.NoteCard.DisplayTitle})
		}
	case "detail", "share":
		token := r.selected[arg]
		if action == "share" {
			var parseErr error
			arg, token, parseErr = selectedNote(ctx, arg, nextHop)
			if parseErr != nil {
				return result{Status: "link_unavailable"}
			}
		}
		d, err := xhs.NewFeedDetailAction(p).GetFeedDetail(ctx, arg, token, false, xhs.DefaultCommentLoadConfig())
		if err != nil || d.Note.NoteID != arg {
			return result{Status: "source_unavailable"}
		}
		out.Items = []item{{ID: arg, Title: d.Note.Title, Text: d.Note.Desc, Date: d.Note.Time}}
	}
	return
}

var manualLogin = func() string { return "not_configured" }

func main() {
	logrus.SetOutput(io.Discard)
	if flag := os.Getenv("ALONG_MANUAL_LOGIN"); flag == "check" || flag == "yes" {
		fmt.Println(manualLogin())
		return
	}
	r := &reader{}
	defer func() {
		if r.browser != nil {
			r.browser.Close()
			time.Sleep(2 * time.Second)
			r.shutdown()
		}
	}()
	s := mcp.NewServer(&mcp.Implementation{Name: "along-xiaohongshu-read", Version: "2.8.1-r1"}, nil)
	tool := func(name, desc string) *mcp.Tool {
		return &mcp.Tool{Name: name, Description: desc, Annotations: &mcp.ToolAnnotations{ReadOnlyHint: true}}
	}
	mcp.AddTool(s, tool("check_login_status", "只查询独立浏览器是否已登录"), func(ctx context.Context, req *mcp.CallToolRequest, args empty) (*mcp.CallToolResult, result, error) {
		return nil, r.run(ctx, "login", ""), nil
	})
	mcp.AddTool(s, tool("search_feeds", "检索公开出行主题，最多六个标题"), func(ctx context.Context, req *mcp.CallToolRequest, args query) (*mcp.CallToolResult, result, error) {
		return nil, r.run(ctx, "search", args.Keyword), nil
	})
	mcp.AddTool(s, tool("get_feed_detail", "读取主动分享的链接或本次搜索中选择的一篇笔记，不加载额外评论"), func(ctx context.Context, req *mcp.CallToolRequest, args selection) (*mcp.CallToolResult, result, error) {
		if args.URL != "" && args.ID == "" {
			return nil, r.run(ctx, "share", args.URL), nil
		}
		if args.URL != "" || args.ID == "" {
			return nil, result{Status: "not_selected"}, nil
		}
		return nil, r.run(ctx, "detail", args.ID), nil
	})
	compareTool(s)
	if err := s.Run(context.Background(), &mcp.StdioTransport{}); err != nil {
		fmt.Fprintln(os.Stderr, "reader ended")
		os.Exit(1)
	}
}
