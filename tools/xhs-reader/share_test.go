package main

import (
	"context"
	"net/netip"
	"net/url"
	"testing"
)

func TestUnsafeEndpoints(t *testing.T) {
	for _, s := range []string{"127.0.0.1", "192.168.0.1", "10.0.0.1", "169.254.169.254", "100.100.100.200", "0.0.0.0", "::1", "::ffff:127.0.0.1"} {
		if publicV4(netip.MustParseAddr(s)) {
			t.Fatalf("unsafe public endpoint %s", s)
		}
	}
	if !publicV4(netip.MustParseAddr("8.8.8.8")) {
		t.Fatal("expected public routing")
	}
}

func TestExplicitLinksOnly(t *testing.T) {
	ctx := context.Background()
	count := 0
	visit := func(_ context.Context, u *url.URL) (*url.URL, error) {
		count++
		return url.Parse("https://www.xiaohongshu.com/explore/00112233445566778899abcd?xsec_token=localonly000")
	}
	for _, s := range []string{"http://127.0.0.1/abc", "https://www.xhslink.com@localhost/abc",
		"https://xhslink.com:1234/a/path", "https://xhslink.com/%2e%2e/test", "file:///x",
		"https://xhslink.com.evil.invalid/a/aa", "https://www.xiaohongshu.com/explore/00112233445566778899abcd"} {
		if _, _, err := selectedNote(ctx, s, visit); err == nil {
			t.Fatal("unexpected link accepted")
		}
	}
	if count != 0 {
		t.Fatal("invalid host reached transport")
	}
	key, _, err := selectedNote(ctx, "http://xhslink.com/a/test", visit)
	if err != nil || key != "00112233445566778899abcd" || count != 1 {
		t.Fatal("short link not resolved")
	}
	for _, dest := range []string{"https://169.254.169.254/internal", "https://unexpected.invalid/a", "https://xhslink.com/a/loop"} {
		n := 0
		handler := func(_ context.Context, u *url.URL) (*url.URL, error) {
			n++
			return url.Parse(dest)
		}
		if _, _, err := selectedNote(ctx, "https://xhslink.com/a/short", handler); err == nil || n > 3 {
			t.Fatal("redirect boundary failed")
		}
	}
}

func TestReaderDoesNotOpenArbitraryDetails(t *testing.T) {
	r := reader{}
	if r.run(context.Background(), "detail", "00112233445566778899abcd").Status != "not_selected" {
		t.Fatal("unselected detail")
	}
	if r.run(context.Background(), "search", "javascript://cache").Status != "invalid_keyword" {
		t.Fatal("input")
	}
	if r.browser != nil {
		t.Fatal("browser started without permission")
	}
}

func TestCleanPublicLink(t *testing.T) {
	const id = "00112233445566778899abcd"
	for _, host := range []string{"www.xiaohongshu.com", "m.xiaohongshu.com", "xiaohongshu.com", "www.rednote.com"} {
		for _, path := range []string{"/explore/", "/discovery/item/"} {
			if publicID("https://"+host+path+id) != id {
				t.Fatal("public note lost")
			}
		}
	}
	for _, input := range []string{"https://a.invalid/explore/" + id,
		"https://www.rednote.com/explore/" + id + "?value=test",
		"https://www.rednote.com/explore/" + id + "#other",
		"https://personal@www.rednote.com/explore/" + id,
		"https://www.rednote.com:3456/explore/" + id,
		"https://m.xiaohongshu.com/explore/" + id + "/other"} {
		if publicID(input) != "" {
			t.Fatal("expected clean public origin")
		}
	}
}
