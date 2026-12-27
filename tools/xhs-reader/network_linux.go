package main

// This CONNECT proxy is private to an individual reader container. Chromium
// and the sharing-link resolver can reach only the selected public sites.
// The browser keeps end-to-end TLS. Neither body nor session is logged.
import (
	"context"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"sync/atomic"
	"time"

	"github.com/go-rod/rod/lib/launcher"
)

type tunnel struct {
	remaining atomic.Int64
}

func networkHost(host string) bool {
	for _, suffix := range []string{"xiaohongshu.com", "xhscdn.com", "rednote.com", "rednotecdn.com"} {
		if host == suffix || strings.HasSuffix(host, "."+suffix) {
			return true
		}
	}
	return false
}

func (t *tunnel) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	host, port, err := net.SplitHostPort(r.Host)
	if err != nil || r.Method != http.MethodConnect || port != "443" ||
		!networkHost(host) || t.remaining.Add(-1) < 0 {
		http.Error(w, "unavailable", http.StatusForbidden)
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 5*time.Second)
	defer cancel()
	ips, err := net.DefaultResolver.LookupNetIP(ctx, "ip4", host)
	if err != nil || len(ips) == 0 {
		http.Error(w, "offline", http.StatusBadGateway)
		return
	}
	for _, ip := range ips {
		if !publicV4(ip) {
			http.Error(w, "unavailable", http.StatusForbidden)
			return
		}
	}
	upstream, err := (&net.Dialer{}).DialContext(ctx, "tcp4", net.JoinHostPort(ips[0].String(), port))
	if err != nil {
		http.Error(w, "offline", http.StatusBadGateway)
		return
	}
	defer upstream.Close()
	client, buffer, err := w.(http.Hijacker).Hijack()
	if err != nil {
		return
	}
	defer client.Close()
	until := time.Now().Add(125 * time.Second)
	upstream.SetDeadline(until)
	client.SetDeadline(until)
	if _, err = fmt.Fprint(client, "HTTP/1.1 200 Connection Established\r\n\r\n"); err != nil {
		return
	}
	go func() {
		io.Copy(upstream, io.LimitReader(buffer, 2<<20))
		upstream.Close()
	}()
	io.Copy(client, io.LimitReader(upstream, 20<<20))
}

func init() {
	restrictBrowser = func(l *launcher.Launcher) func() {
		ln, err := net.Listen("tcp4", "127.0.0.1:0")
		if err != nil {
			panic(unavailable)
		}
		proxy := &tunnel{}
		proxy.remaining.Store(72)
		server := &http.Server{Handler: proxy, ReadHeaderTimeout: 4 * time.Second, MaxHeaderBytes: 16 << 10}
		go server.Serve(ln)
		l.Proxy("http://"+ln.Addr().String()).Set("proxy-bypass-list", "<-loopback>").
			Set("disable-quic").Set("disable-extensions").Set("disable-background-networking").
			Set("force-webrtc-ip-handling-policy", "disable_non_proxied_udp").
			Set("disable-component-update").Leakless(false)
		return func() { server.Close() }
	}
}
