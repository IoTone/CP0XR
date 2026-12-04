// cp0xr runs a shell in a PTY, shows it on the local terminal, and mirrors its
// output over a WebSocket to an A-Frame XR page served through a Cloudflare
// quick tunnel. A QR code for the tunnel URL is printed before the shell starts.
package main

import (
	"bufio"
	"context"
	"crypto/rand"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"io/fs"
	"log"
	"net"
	"net/http"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/coder/websocket"
	"github.com/creack/pty"
	"github.com/skip2/go-qrcode"
	"golang.org/x/term"

	"github.com/IoTone/CP0XR/web"
)

const (
	replayBytes  = 256 << 10 // output kept so late joiners see the current screen
	clientQueue  = 256       // frames buffered per client before it is dropped
	pingInterval = 30 * time.Second
	tunnelWait   = 30 * time.Second
)

type frame struct {
	text bool
	data []byte
}

type client struct{ ch chan frame }

// hub fans PTY output out to WebSocket clients and keeps a replay buffer.
type hub struct {
	mu         sync.Mutex
	replay     []byte
	cols, rows int
	clients    map[*client]struct{}
	grid       *grid // server-side screen for /grid clients
}

func newHub() *hub {
	return &hub{cols: 80, rows: 24, clients: map[*client]struct{}{}, grid: newGrid(80, 24)}
}

func sizeFrame(cols, rows int) frame {
	b, _ := json.Marshal(map[string]any{"t": "size", "cols": cols, "rows": rows})
	return frame{text: true, data: b}
}

func (h *hub) sendLocked(f frame) {
	for c := range h.clients {
		select {
		case c.ch <- f:
		default: // too slow: drop it, the page reconnects and replays
			delete(h.clients, c)
			close(c.ch)
		}
	}
}

func (h *hub) output(p []byte) {
	if h.grid != nil {
		h.grid.write(p)
	}
	data := append([]byte(nil), p...)
	h.mu.Lock()
	defer h.mu.Unlock()
	h.replay = append(h.replay, data...)
	if over := len(h.replay) - replayBytes; over > 0 {
		h.replay = append([]byte(nil), h.replay[over:]...)
	}
	h.sendLocked(frame{data: data})
}

func (h *hub) resize(cols, rows int) {
	if h.grid != nil {
		h.grid.resize(cols, rows)
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	h.cols, h.rows = cols, rows
	h.sendLocked(sizeFrame(cols, rows))
}

func (h *hub) text(v map[string]any) {
	b, _ := json.Marshal(v)
	h.mu.Lock()
	defer h.mu.Unlock()
	h.sendLocked(frame{text: true, data: b})
}

// join registers a client with the size and replay already queued, so no
// output can slip between the snapshot and the live stream.
func (h *hub) join() *client {
	c := &client{ch: make(chan frame, clientQueue)}
	h.mu.Lock()
	defer h.mu.Unlock()
	c.ch <- sizeFrame(h.cols, h.rows)
	if len(h.replay) > 0 {
		c.ch <- frame{data: append([]byte(nil), h.replay...)}
	}
	h.clients[c] = struct{}{}
	return c
}

func (h *hub) leave(c *client) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if _, ok := h.clients[c]; ok {
		delete(h.clients, c)
		close(c.ch)
	}
}

type server struct {
	grid       *grid
	hub        *hub
	token      string
	allowInput bool
	xrConfig   json.RawMessage
	ptmx       *os.File
	inMu       sync.Mutex
	onFind     func() // called on POST /find, before the LCD blinks
	size       sizer
}

func (s *server) handleWS(w http.ResponseWriter, r *http.Request) {
	got := r.URL.Query().Get("t")
	if subtle.ConstantTimeCompare([]byte(got), []byte(s.token)) != 1 {
		http.Error(w, "bad token", http.StatusForbidden)
		return
	}
	conn, err := websocket.Accept(w, r, nil)
	if err != nil {
		return
	}
	defer conn.CloseNow()
	conn.SetReadLimit(64 << 10)

	ctx, cancel := context.WithCancel(r.Context())
	defer cancel()
	c := s.hub.join()
	defer s.hub.leave(c)

	go func() { // reader: optional keyboard input from the browser
		defer cancel()
		for {
			typ, data, err := conn.Read(ctx)
			if err != nil {
				return
			}
			if typ != websocket.MessageText || !s.allowInput {
				continue
			}
			var m struct{ T, D string }
			if json.Unmarshal(data, &m) == nil && m.T == "in" {
				s.inMu.Lock()
				_, _ = io.WriteString(s.ptmx, m.D)
				s.inMu.Unlock()
			}
		}
	}()

	ping := time.NewTicker(pingInterval)
	defer ping.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ping.C:
			if conn.Ping(ctx) != nil {
				return
			}
		case f, ok := <-c.ch:
			if !ok {
				conn.Close(websocket.StatusPolicyViolation, "client too slow")
				return
			}
			typ := websocket.MessageBinary
			if f.text {
				typ = websocket.MessageText
			}
			wctx, wcancel := context.WithTimeout(ctx, 10*time.Second)
			err := conn.Write(wctx, typ, f.data)
			wcancel()
			if err != nil {
				return
			}
		}
	}
}

func (s *server) handleConfig(w http.ResponseWriter, _ *http.Request) {
	cfg := map[string]any{"allowInput": s.allowInput}
	if s.xrConfig != nil {
		cfg["xr"] = s.xrConfig
	}
	b, _ := json.Marshal(cfg)
	w.Header().Set("Content-Type", "application/javascript")
	w.Header().Set("Cache-Control", "no-store")
	fmt.Fprintf(w, "window.CP0XR_CONFIG = %s;\n", b)
}

func noCache(h http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !strings.HasPrefix(r.URL.Path, "/vendor/") {
			w.Header().Set("Cache-Control", "no-cache")
		}
		h.ServeHTTP(w, r)
	})
}

// findCloudflared looks on PATH, then beside this binary, then in
// ~/.local/bin. The last two matter on the device: neither an SSH command nor
// the launcher gives us a login shell's PATH.
func findCloudflared() (string, error) {
	if p, err := exec.LookPath("cloudflared"); err == nil {
		return p, nil
	}
	var dirs []string
	if exe, err := os.Executable(); err == nil {
		dirs = append(dirs, filepath.Dir(exe))
	}
	if home, err := os.UserHomeDir(); err == nil {
		dirs = append(dirs, filepath.Join(home, ".local", "bin"))
	}
	for _, d := range dirs {
		p := filepath.Join(d, "cloudflared")
		if st, err := os.Stat(p); err == nil && st.Mode()&0o111 != 0 {
			return p, nil
		}
	}
	return "", errors.New("cloudflared not found on PATH, beside cp0xr, or in ~/.local/bin")
}

var tunnelURL = regexp.MustCompile(`https://[a-z0-9-]+\.trycloudflare\.com`)

// startTunnel launches a Cloudflare quick tunnel to target and returns its
// public URL. The process keeps running until killed.
func startTunnel(target string) (*exec.Cmd, string, error) {
	bin, err := findCloudflared()
	if err != nil {
		return nil, "", err
	}
	cmd := exec.Command(bin, "tunnel", "--no-autoupdate", "--url", target)
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true} // keep tty signals away from it
	stderr, err := cmd.StderrPipe()
	if err != nil {
		return nil, "", err
	}
	if err := cmd.Start(); err != nil {
		return nil, "", err
	}
	found := make(chan string, 1)
	var last atomic.Value // cloudflared's last line: its reason when it gives up
	go func() {
		sc := bufio.NewScanner(stderr)
		sent := false
		for sc.Scan() { // keep draining so cloudflared never blocks on the pipe
			if !sent {
				last.Store(sc.Text())
				if u := tunnelURL.FindString(sc.Text()); u != "" {
					found <- u
					sent = true
				}
			}
		}
		if !sent {
			close(found)
		}
	}()
	select {
	case u, ok := <-found:
		if !ok {
			go cmd.Wait() // reap it
			why, _ := last.Load().(string)
			if strings.Contains(why, "429") {
				why = "Cloudflare is rate-limiting new quick tunnels from this network; try again later"
			}
			return nil, "", fmt.Errorf("cloudflared gave up: %s", why)
		}
		return cmd, u, nil
	case <-time.After(tunnelWait):
		_ = cmd.Process.Kill()
		go cmd.Wait()
		return nil, "", errors.New("timed out waiting for the tunnel URL")
	}
}

// waitTunnelName waits until the tunnel's hostname resolves publicly. It asks
// Cloudflare's resolver over HTTPS rather than the local one, so an early
// "no such name" is not cached on this network.
func waitTunnelName(tunnelURL string, limit time.Duration) bool {
	host := strings.TrimPrefix(tunnelURL, "https://")
	client := &http.Client{Timeout: 5 * time.Second}
	for deadline := time.Now().Add(limit); time.Now().Before(deadline); time.Sleep(time.Second) {
		req, err := http.NewRequest("GET", "https://1.1.1.1/dns-query?type=A&name="+host, nil)
		if err != nil {
			return false
		}
		req.Header.Set("accept", "application/dns-json")
		resp, err := client.Do(req)
		if err != nil {
			continue
		}
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<16))
		resp.Body.Close()
		if strings.Contains(string(body), `"Answer"`) {
			return true
		}
	}
	return false
}

// serveLAN also serves mux on this machine's Wi-Fi/LAN address, on the same
// port as ln, and returns its http:// URL. The token still gates every
// stream, but the traffic is not encrypted.
func serveLAN(ln net.Listener, mux http.Handler) (string, error) {
	// No packet is sent: connecting a UDP socket only picks the outgoing address.
	c, err := net.Dial("udp", "192.0.2.1:9")
	if err != nil {
		return "", err
	}
	ip := c.LocalAddr().(*net.UDPAddr).IP
	c.Close()
	if ip.IsLoopback() {
		return "", errors.New("only a loopback address")
	}
	addr := net.JoinHostPort(ip.String(), strconv.Itoa(ln.Addr().(*net.TCPAddr).Port))
	lan, err := net.Listen("tcp", addr)
	if err != nil {
		return "", err
	}
	go func() { _ = http.Serve(lan, mux) }()
	return "http://" + addr, nil
}

// Geometry of the APPLaunch terminal on the Cardputer Zero LCD: 7x15 px cells
// under a 20 px top bar (45x10 cells on the 320x170 screen).
const (
	lcdCellW, lcdCellH = 7, 15
	lcdTermTop         = 20
)

// showQR presents the join URL and reports whether it went to the LCD.
//
// On the Cardputer Zero the launcher's terminal has only 10 rows, far too few
// for a text QR, so the code is painted into the LCD framebuffer over a block
// of white terminal cells. The launcher repaints only cells whose content
// changes, so the picture survives; it is repainted while waiting in case the
// launcher drew the white cells after us. Elsewhere the QR is printed with
// half-block characters when the terminal is tall enough.
func showQR(url string) (onLCD bool) {
	fb, err := findFramebuffer()
	if err != nil {
		if q, err := qrcode.New(url, qrcode.Low); err == nil {
			text := q.ToSmallString(false)
			_, rows, err := term.GetSize(int(os.Stdout.Fd()))
			if err != nil || strings.Count(text, "\n") < rows {
				// Raw mode may already be active, so emit CRLF line endings.
				fmt.Print(strings.ReplaceAll(text, "\n", "\r\n"))
			}
		}
		fmt.Printf("%s\r\n", url)
		return false
	}

	cols, rows, err := term.GetSize(int(os.Stdout.Fd()))
	if err != nil || rows*lcdCellH > fb.height-lcdTermTop {
		cols, rows = (fb.width)/lcdCellW, (fb.height-lcdTermTop)/lcdCellH
	}
	side := rows * lcdCellH
	qrCols := min((side+lcdCellW-1)/lcdCellW, cols)
	host := strings.TrimPrefix(strings.TrimPrefix(url, "https://"), "http://")
	if i := strings.IndexByte(host, '/'); i >= 0 {
		host = host[:i]
	}
	notes := append([]string{"CP0XR", "scan to join"}, wrapText(host, cols-qrCols-1)...)
	notes = append(notes, "", "any key: shell")

	var b strings.Builder
	b.WriteString("\x1b[2J\x1b[H")
	for r := 0; r < rows; r++ {
		fmt.Fprintf(&b, "\x1b[%d;1H\x1b[107m%s\x1b[0m", r+1, strings.Repeat(" ", qrCols))
		if r < len(notes) {
			b.WriteString(" " + notes[r])
		}
	}
	fmt.Print(b.String())

	paint := func() error {
		_, err := fb.drawQR(url, 0, lcdTermTop, qrCols*lcdCellW, side)
		return err
	}
	if err := paint(); err != nil {
		fmt.Printf("\x1b[2J\x1b[Hcp0xr: LCD QR failed: %v\r\n%s\r\n", err, url)
		return false
	}
	waitKey(paint)
	fmt.Print("\x1b[2J\x1b[H")
	return true
}

func wrapText(s string, width int) []string {
	if width < 4 {
		return nil
	}
	var out []string
	for len(s) > width {
		out = append(out, s[:width])
		s = s[width:]
	}
	return append(out, s)
}

// waitKey blocks until a key is pressed, calling repaint a few times a second.
// Without a terminal on stdin it repaints once more and returns.
func waitKey(repaint func() error) {
	fd := int(os.Stdin.Fd())
	if !term.IsTerminal(fd) {
		time.Sleep(300 * time.Millisecond)
		_ = repaint()
		return
	}
	if old, err := term.MakeRaw(fd); err == nil {
		defer term.Restore(fd, old)
	}
	key := make(chan struct{})
	go func() {
		_, _ = os.Stdin.Read(make([]byte, 16))
		close(key)
	}()
	tick := time.NewTicker(300 * time.Millisecond)
	defer tick.Stop()
	for {
		select {
		case <-key:
			return
		case <-tick.C:
			_ = repaint()
		}
	}
}

func randomToken() string {
	// 40 bits: short enough to keep the QR at version 4 (33 modules), which
	// is what lets it use 4 px modules in the 150 px tall terminal area.
	b := make([]byte, 5)
	if _, err := rand.Read(b); err != nil {
		log.Fatal(err)
	}
	return hex.EncodeToString(b)
}

func main() {
	if len(os.Args) > 1 && os.Args[1] == "qr" {
		u := os.Getenv("CP0XR_URL")
		if u == "" {
			fmt.Fprintln(os.Stderr, "CP0XR_URL is not set; run this inside a cp0xr shell")
			os.Exit(1)
		}
		showQR(u)
		return
	}
	if len(os.Args) > 1 && os.Args[1] == "ble" {
		// Ask the running cp0xr (our parent session) to advertise again.
		pid, err := strconv.Atoi(os.Getenv("CP0XR_PID"))
		if err != nil {
			fmt.Fprintln(os.Stderr, "CP0XR_PID is not set; run this inside a cp0xr shell")
			os.Exit(1)
		}
		if err := syscall.Kill(pid, syscall.SIGUSR1); err != nil {
			fmt.Fprintln(os.Stderr, "cp0xr:", err)
			os.Exit(1)
		}
		fmt.Println("cp0xr: advertising the join URL over BLE again")
		return
	}

	addr := flag.String("addr", "127.0.0.1:7681", "local listen address")
	noTunnel := flag.Bool("no-tunnel", false, "do not start a Cloudflare quick tunnel")
	allowInput := flag.Bool("allow-input", false, "let XR viewers type into the shell (anyone with the URL)")
	shell := flag.String("shell", "", "shell to run (default $SHELL, then /bin/sh)")
	webDir := flag.String("web", "", "serve the frontend from this directory instead of the embedded copy")
	xrConfig := flag.String("xr-config", "", "JSON file of XR look-and-feel overrides passed to the page")
	useQR := flag.Bool("qr", true, "show the join QR (for WebXR browsers) before the shell starts")
	useBLE := flag.Bool("ble", false, "advertise the join URL over BLE (for native clients such as the Spectacles Lens)")
	bleWindow := flag.Duration("ble-window", 2*time.Minute, "how long each BLE advertising window lasts (0: until exit); `cp0xr ble` opens another")
	useLAN := flag.Bool("lan", false, "if the tunnel fails, serve on the Wi-Fi address instead (plain HTTP: native clients only, not WebXR)")
	flag.Parse()
	log.SetFlags(0)
	log.SetPrefix("cp0xr: ")

	srv := &server{hub: newHub(), token: randomToken(), allowInput: *allowInput}
	srv.grid = srv.hub.grid
	if *xrConfig != "" {
		b, err := os.ReadFile(*xrConfig)
		if err != nil {
			log.Fatal(err)
		}
		if !json.Valid(b) {
			log.Fatalf("%s is not valid JSON", *xrConfig)
		}
		srv.xrConfig = b
	}

	var static fs.FS = web.FS
	if *webDir != "" {
		static = os.DirFS(*webDir)
	}
	mux := http.NewServeMux()
	mux.HandleFunc("/ws", srv.handleWS)
	mux.HandleFunc("/grid", srv.handleGrid)
	mux.HandleFunc("/find", srv.handleFind)
	mux.HandleFunc("/size", srv.handleSize)
	mux.HandleFunc("/config.js", srv.handleConfig)
	mux.Handle("/", noCache(http.FileServer(http.FS(static))))

	ln, err := net.Listen("tcp", *addr)
	if err != nil {
		log.Fatal(err)
	}
	go func() { log.Fatal(http.Serve(ln, mux)) }()

	local := "http://" + ln.Addr().String()
	public := local
	var tunnel *exec.Cmd
	if !*noTunnel {
		fmt.Println("cp0xr: opening Cloudflare tunnel…")
		var turl string
		tunnel, turl, err = startTunnel(local)
		if err != nil {
			fmt.Printf("cp0xr: no tunnel (%v)\n", err)
			if *useLAN {
				if lan, lerr := serveLAN(ln, mux); lerr != nil {
					fmt.Printf("cp0xr: no Wi-Fi address either (%v); serving locally only\n", lerr)
				} else {
					public = lan
					fmt.Printf("cp0xr: serving on the local network at %s (same Wi-Fi only, not encrypted)\n", lan)
				}
			} else {
				fmt.Println("cp0xr: serving locally only")
			}
		} else {
			public = turl
			// The name is brand new. Advertising it before it resolves makes
			// clients (and the Wi-Fi router) remember "no such name".
			if !waitTunnelName(turl, 30*time.Second) {
				fmt.Println("cp0xr: the tunnel's name is slow to appear; joining may take a minute")
			}
		}
	}
	joinURL := public + "/?t=" + srv.token
	var beacon *bleBeacon
	if *useBLE && public == local && !*noTunnel {
		// A loopback address is useless to another device; say so instead of
		// advertising it.
		fmt.Printf("cp0xr: BLE: not advertising, there is no address the glasses can reach\r\n")
	} else if *useBLE {
		if beacon, err = startBLE(joinURL, *bleWindow); err != nil {
			fmt.Printf("cp0xr: no BLE (%v)\r\n", err)
		} else {
			fmt.Printf("cp0xr: BLE: advertising the join URL for %v (cp0xr ble: again)\r\n", *bleWindow)
			srv.onFind = func() { _ = beacon.Rearm() }
			rearm := make(chan os.Signal, 1)
			signal.Notify(rearm, syscall.SIGUSR1)
			go func() {
				for range rearm {
					if err := beacon.Rearm(); err != nil {
						fmt.Printf("cp0xr: BLE: %v\r\n", err)
					}
				}
			}()
		}
	}
	onLCD := false
	if *useQR {
		onLCD = showQR(joinURL)
	} else {
		fmt.Printf("%s\r\n", joinURL)
	}
	if public != local && !onLCD {
		fmt.Printf("local: %s/?t=%s\n", local, srv.token)
	}
	if *allowInput {
		fmt.Println("cp0xr: WARNING: viewers with this URL can type into your shell")
	}

	sh := *shell
	if sh == "" {
		sh = os.Getenv("SHELL")
	}
	if sh == "" {
		sh = "/bin/sh"
	}
	cmd := exec.Command(sh)
	cmd.Env = append(os.Environ(), "CP0XR_URL="+joinURL, fmt.Sprintf("CP0XR_PID=%d", os.Getpid()))
	if os.Getenv("TERM") == "" {
		cmd.Env = append(cmd.Env, "TERM=xterm-256color")
	}

	stdinFd := int(os.Stdin.Fd())
	interactive := term.IsTerminal(stdinFd)
	size := &pty.Winsize{Cols: 80, Rows: 24}
	if interactive {
		if ws, err := pty.GetsizeFull(os.Stdin); err == nil {
			size = ws
		}
	}
	ptmx, err := pty.StartWithSize(cmd, size)
	if err != nil {
		log.Fatal(err)
	}
	srv.ptmx = ptmx
	srv.size.interactive = interactive
	srv.localResized(*size)
	go srv.viewportLoop()

	restore := func() {}
	if interactive {
		if old, err := term.MakeRaw(stdinFd); err == nil {
			restore = func() { _ = term.Restore(stdinFd, old) }
		}
		winch := make(chan os.Signal, 1)
		signal.Notify(winch, syscall.SIGWINCH)
		go func() {
			for range winch {
				if ws, err := pty.GetsizeFull(os.Stdin); err == nil {
					srv.localResized(*ws)
				}
			}
		}()
		go func() {
			buf := make([]byte, 4096)
			for {
				n, err := os.Stdin.Read(buf)
				if n > 0 {
					srv.inMu.Lock()
					_, _ = ptmx.Write(buf[:n])
					srv.inMu.Unlock()
				}
				if err != nil {
					return
				}
			}
		}()
	}

	cleanup := func() {
		restore()
		if beacon != nil {
			beacon.Stop()
		}
		if tunnel != nil && tunnel.Process != nil {
			_ = tunnel.Process.Kill()
		}
	}
	term_ := make(chan os.Signal, 1)
	signal.Notify(term_, syscall.SIGTERM, syscall.SIGHUP, syscall.SIGINT)
	go func() {
		for sig := range term_ {
			if sig != syscall.SIGINT || !interactive {
				break
			}
			// The local terminal is raw, so Ctrl-C normally arrives as a
			// byte. A terminal that signals us instead means the same thing:
			// interrupt what runs in the shell, not the session.
			srv.inMu.Lock()
			_, _ = ptmx.Write([]byte{3})
			srv.inMu.Unlock()
		}
		_ = cmd.Process.Signal(syscall.SIGHUP)
		cleanup()
		os.Exit(1)
	}()

	buf := make([]byte, 32<<10)
	for {
		n, err := ptmx.Read(buf)
		if n > 0 {
			srv.hub.output(buf[:n]) // first, so the emulated screen is never behind
			srv.localOut(buf[:n])
		}
		if err != nil {
			break
		}
	}
	_ = cmd.Wait()
	srv.hub.text(map[string]any{"t": "exit"})
	time.Sleep(200 * time.Millisecond) // let the exit notice flush
	cleanup()
	fmt.Println("cp0xr: session ended")
}
