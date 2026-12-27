package main

import (
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"regexp"
	"strings"
	"time"
)

// Only the short-link host receives a bounded, cookie-free HTTP request.
// The terminal note is read by the pinned, signed-in action after selection.
// Neither a redirect target nor an argument can replace the browser origin.
var (
	unavailable = errors.New("selected link unavailable")
	shortPath   = regexp.MustCompile("^/[0-9a-zA-Z/_-]{3,180}$")
	targetPath  = regexp.MustCompile("^/(?:explore|discovery/item)/([a-fA-F0-9]{24})/?$")
	tokenFormat = regexp.MustCompile("^[a-zA-Z0-9_=-]{10,500}$")
	denied      = []netip.Prefix{
		netip.MustParsePrefix("0.0.0.0/8"), netip.MustParsePrefix("100.64.0.0/10"),
		netip.MustParsePrefix("192.0.0.0/24"), netip.MustParsePrefix("192.0.2.0/24"),
		netip.MustParsePrefix("198.18.0.0/15"), netip.MustParsePrefix("198.51.100.0/24"),
		netip.MustParsePrefix("203.0.113.0/24"), netip.MustParsePrefix("240.0.0.0/4"),
	}
)

func publicV4(ip netip.Addr) bool {
	ip = ip.Unmap()
	if !ip.Is4() || !ip.IsGlobalUnicast() || ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast() {
		return false
	}
	for _, subnet := range denied {
		if subnet.Contains(ip) {
			return false
		}
	}
	return true
}

func direct(ctx context.Context, network, address string) (net.Conn, error) {
	host, port, err := net.SplitHostPort(address)
	if err != nil || port != "443" || (host != "xhslink.com" && host != "www.xhslink.com") {
		return nil, unavailable
	}
	ips, err := net.DefaultResolver.LookupNetIP(ctx, "ip4", host)
	if err != nil || len(ips) == 0 {
		return nil, unavailable
	}
	for _, addr := range ips {
		if !publicV4(addr) {
			return nil, unavailable
		}
	}
	dialer := net.Dialer{Timeout: 4 * time.Second}
	return dialer.DialContext(ctx, "tcp4", net.JoinHostPort(ips[0].String(), "443"))
}

type redirectStep func(context.Context, *url.URL) (*url.URL, error)

func nextHop(ctx context.Context, u *url.URL) (*url.URL, error) {
	t := &http.Transport{DialContext: direct, DisableCompression: true, DisableKeepAlives: true,
		MaxResponseHeaderBytes: 16 << 10, TLSHandshakeTimeout: 4 * time.Second}
	defer t.CloseIdleConnections()
	c := http.Client{Transport: t, Timeout: 7 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	u.RawQuery = ""
	u.Fragment = ""
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u.String(), nil)
	if err != nil {
		return nil, unavailable
	}
	req.Header.Set("User-Agent", "AlongTravel/8.0 (user-selected note link)")
	resp, err := c.Do(req)
	if err != nil {
		return nil, unavailable
	}
	defer resp.Body.Close()
	if resp.StatusCode != 301 && resp.StatusCode != 302 && resp.StatusCode != 303 && resp.StatusCode != 307 && resp.StatusCode != 308 {
		return nil, unavailable
	}
	_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 4096))
	return resp.Location()
}

// Only a canonical public note ID can be used when a sharing credential is
// absent. Never carry a supplied query string, fragment or host to Chromium.
func publicID(raw string) string {
	if len(raw) > 2400 || strings.ContainsAny(raw, "\\\n\r\t ") {
		return ""
	}
	u, err := url.Parse(raw)
	if err != nil || u.User != nil || u.Scheme != "https" || u.RawPath != "" || u.RawQuery != "" ||
		u.ForceQuery || u.Fragment != "" || u.Opaque != "" {
		return ""
	}
	switch strings.ToLower(u.Host) {
	case "www.xiaohongshu.com", "xiaohongshu.com", "m.xiaohongshu.com", "www.rednote.com":
		if m := targetPath.FindStringSubmatch(u.Path); len(m) == 2 {
			return m[1]
		}
	}
	return ""
}

func selectedNote(ctx context.Context, raw string, next redirectStep) (string, string, error) {
	if len(raw) > 2400 || strings.ContainsAny(raw, "\\\n\r\t ") {
		return "", "", unavailable
	}
	u, err := url.Parse(raw)
	for hops := 0; hops <= 3; hops++ {
		if err != nil || u == nil || u.User != nil || u.Opaque != "" || u.RawPath != "" ||
			len(u.String()) > 2400 || (u.Scheme != "https" && !(hops == 0 && u.Scheme == "http")) {
			return "", "", unavailable
		}
		u.Scheme = "https"
		switch strings.ToLower(u.Host) {
		case "xhslink.com", "www.xhslink.com":
			if hops == 3 || !shortPath.MatchString(u.Path) {
				return "", "", unavailable
			}
			u, err = next(ctx, u)
		case "www.xiaohongshu.com", "xiaohongshu.com", "m.xiaohongshu.com", "www.rednote.com":
			m := targetPath.FindStringSubmatch(u.Path)
			token := u.Query().Get("xsec_token")
			if len(m) != 2 || !tokenFormat.MatchString(token) {
				return "", "", unavailable
			}
			return m[1], token, nil
		default:
			return "", "", unavailable
		}
	}
	return "", "", unavailable
}
