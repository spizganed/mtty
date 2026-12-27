package pp

import (
	"bytes"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"sync"
	"time"
)

// The protocol of the adb server: a request is four hex digits of length and the text, the answer is OKAY or FAIL.
// pp starts the adb program only when no device answers (recoverDevice).

func adbAddr() string {
	host, port := os.Getenv("ANDROID_ADB_SERVER_ADDRESS"), os.Getenv("ANDROID_ADB_SERVER_PORT")
	if host == "" {
		host = "127.0.0.1"
	}
	if port == "" {
		port = "5037"
	}
	return net.JoinHostPort(host, port)
}

// adbError is what the adb server says when it refuses a request.
type adbError string

func (e adbError) Error() string { return string(e) }

func adbAsk(c net.Conn, request string) error {
	if _, err := fmt.Fprintf(c, "%04x%s", len(request), request); err != nil {
		return err
	}
	status := make([]byte, 4)
	if _, err := io.ReadFull(c, status); err != nil {
		return err
	}
	if string(status) == "OKAY" {
		return nil
	}
	text, _ := adbText(c)
	return adbError(text)
}

func adbText(c net.Conn) (string, error) {
	size := make([]byte, 4)
	if _, err := io.ReadFull(c, size); err != nil {
		return "", err
	}
	n, err := strconv.ParseUint(string(size), 16, 16)
	if err != nil {
		return "", err
	}
	text := make([]byte, n)
	_, err = io.ReadFull(c, text)
	return string(text), err
}

func adbConn() (net.Conn, error) {
	c, err := net.DialTimeout("tcp", adbAddr(), 5*time.Second)
	if err == nil {
		c.SetDeadline(time.Now().Add(30 * time.Second))
	}
	return c, err
}

func transport() (net.Conn, error) {
	c, err := adbConn()
	if err != nil {
		return nil, err
	}
	to := "host:transport-any"
	if s := os.Getenv("ANDROID_SERIAL"); s != "" {
		to = "host:transport:" + s
	}
	if err := adbAsk(c, to); err != nil {
		c.Close()
		return nil, err
	}
	return c, nil
}

// openService connects to a service of the phone. With no device it tries once to get one back.
func (a *app) openService(service string) (net.Conn, error) {
	c, err := transport()
	if err != nil && !a.recovered {
		a.recovered = true
		if deviceReady() {
			return nil, fmt.Errorf("pp: adb: %w. With several devices, set ANDROID_SERIAL.", err)
		}
		if !recoverDevice() {
			return nil, errors.New("pp: no adb device. Turn on Wireless debugging (Settings, System, Developer options) and run again.")
		}
		c, err = transport()
	}
	if err != nil {
		return nil, fmt.Errorf("pp: adb: %w", err)
	}
	if err := adbAsk(c, service); err != nil {
		c.Close()
		return nil, err
	}
	return c, nil
}

// shell runs a command as the shell user of the phone: its output, its error output and its exit code.
func (a *app) shell(cmd string) (string, string, int, error) {
	c, err := a.openService("shell,v2,raw:" + cmd)
	if err != nil {
		return "", "", 1, err
	}
	defer c.Close()
	c.Write([]byte{3, 0, 0, 0, 0}) // no stdin
	var out [2]bytes.Buffer
	head := make([]byte, 5)
	for {
		if _, err := io.ReadFull(c, head); err != nil {
			return "", "", 1, fmt.Errorf("pp: adb shell: %w", err)
		}
		n := int64(binary.LittleEndian.Uint32(head[1:]))
		switch head[0] {
		case 1, 2:
			_, err = io.CopyN(&out[head[0]-1], c, n)
		case 3:
			code := make([]byte, n)
			if _, err = io.ReadFull(c, code); err == nil && n > 0 {
				return out[0].String(), out[1].String(), int(code[0]), nil
			}
		default:
			_, err = io.CopyN(io.Discard, c, n)
		}
		if err != nil {
			return "", "", 1, fmt.Errorf("pp: adb shell: %w", err)
		}
	}
}

// sh is shell for a command whose output counts and whose exit code does not.
func (a *app) sh(cmd string) string {
	out, _, _, err := a.shell(cmd)
	if err != nil {
		panic(fail{1, err.Error()})
	}
	return strings.TrimSpace(out)
}

func (a *app) execOut(cmd string) ([]byte, error) {
	c, err := a.openService("exec:" + cmd)
	if err != nil {
		return nil, err
	}
	defer c.Close()
	return io.ReadAll(c)
}

func (a *app) push(data []byte, path string) error {
	c, err := a.openService("sync:")
	if err != nil {
		return err
	}
	defer c.Close()
	send := func(id string, n int, body []byte) {
		c.Write(append(binary.LittleEndian.AppendUint32([]byte(id), uint32(n)), body...))
	}
	to := path + ",33188" // 0100644
	send("SEND", len(to), []byte(to))
	for len(data) > 0 {
		n := min(len(data), 65536)
		send("DATA", n, data[:n])
		data = data[n:]
	}
	send("DONE", int(time.Now().Unix()), nil)
	head := make([]byte, 8)
	if _, err := io.ReadFull(c, head); err != nil {
		return err
	}
	if string(head[:4]) != "OKAY" {
		text := make([]byte, binary.LittleEndian.Uint32(head[4:])&0xffff)
		io.ReadFull(c, text)
		return adbError(text)
	}
	return nil
}

func deviceReady() bool {
	c, err := adbConn()
	if err != nil {
		return false
	}
	defer c.Close()
	if adbAsk(c, "host:devices") != nil {
		return false
	}
	list, _ := adbText(c)
	return strings.Contains(list, "\tdevice\n")
}

// Ready gets a device back when none answers, and gives the exit code: the command adb-ready of mtty.
func Ready() int {
	if deviceReady() || recoverDevice() {
		return 0
	}
	fmt.Fprintln(os.Stderr, "adb-ready: no adb device. Turn on Wireless debugging (Settings, System, Developer options) and run again.")
	return 1
}

// recoverDevice does what bin/adb-ready does for pt. A hung adb server shows the device as offline: start it again. After a phone
// restart adbd listens on no port: find the Wireless debugging service (mDNS, then a scan of its ports), and open port 5555.
func recoverDevice() bool {
	adb := func(args ...string) string {
		c := exec.Command("adb", args...)
		c.Env = append(os.Environ(), AgentEnv+"=") // no guard: this is pp itself
		out, _ := c.CombinedOutput()
		return string(out)
	}
	wait := func(seconds int) bool {
		for range seconds {
			if deviceReady() {
				return true
			}
			time.Sleep(time.Second)
		}
		return false
	}
	adb("kill-server")
	adb("start-server")
	if to := os.Getenv("ADB_READY_ADDR"); to != "" {
		adb("connect", to)
	}
	if wait(10) {
		return true
	}
	service := ""
	for l := range strings.Lines(adb("mdns", "services")) {
		if f := strings.Fields(l); strings.Contains(l, "_adb-tls-connect") {
			service = f[len(f)-1]
			break
		}
	}
	if service == "" {
		for _, port := range openPorts(30000, 50000) {
			to := fmt.Sprintf("127.0.0.1:%d", port)
			if strings.HasPrefix(adb("connect", to), "connected") {
				service = to
				break
			}
			adb("disconnect", to)
		}
	}
	if service == "" {
		return false
	}
	adb("connect", service)
	adb("-s", service, "tcpip", "5555")
	time.Sleep(2 * time.Second)
	adb("connect", "localhost:5555")
	return wait(5)
}

func openPorts(from, to int) []int {
	open := make([]bool, to-from+1)
	slots := make(chan struct{}, 400)
	var all sync.WaitGroup
	for i := range open {
		slots <- struct{}{}
		all.Go(func() {
			if c, err := net.DialTimeout("tcp", fmt.Sprintf("127.0.0.1:%d", from+i), 300*time.Millisecond); err == nil {
				c.Close()
				open[i] = true
			}
			<-slots
		})
	}
	all.Wait()
	var ports []int
	for i, ok := range open {
		if ok {
			ports = append(ports, from+i)
		}
	}
	return ports
}

// quote makes one word for the shell of the phone.
func quote(s string) string { return "'" + strings.ReplaceAll(s, "'", `'\''`) + "'" }
