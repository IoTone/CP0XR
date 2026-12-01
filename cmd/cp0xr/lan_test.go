package main

import (
	"io"
	"net"
	"net/http"
	"strings"
	"testing"
)

func TestServeLAN(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	mux := http.NewServeMux()
	mux.HandleFunc("/", func(w http.ResponseWriter, _ *http.Request) { io.WriteString(w, "ok") })
	url, err := serveLAN(ln, mux)
	if err != nil {
		t.Skipf("no LAN address on this machine: %v", err)
	}
	if strings.Contains(url, "127.0.0.1") {
		t.Fatalf("LAN URL is loopback: %s", url)
	}
	if !strings.HasSuffix(url, ln.Addr().String()[strings.LastIndex(ln.Addr().String(), ":"):]) {
		t.Fatalf("LAN URL %s does not reuse the port of %s", url, ln.Addr())
	}
	resp, err := http.Get(url + "/")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if b, _ := io.ReadAll(resp.Body); string(b) != "ok" {
		t.Fatalf("got %q", b)
	}
}
