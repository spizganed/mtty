package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"fmt"
	"math/big"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"time"
)

// https for mtty Remote. No authority gives a certificate for an address at home, so mtty makes its own, and the browser asks once.

const (
	webCertLife  = 800 * 24 * time.Hour // macOS takes no more than 825 days
	webCertRenew = 30 * 24 * time.Hour
	webPeekTime  = 10 * time.Second
	webPeeks     = 64 // links that have not said a word yet
)

// webCert reads the certificate of this phone, or makes one.
func webCert(path string) (*tls.Certificate, error) {
	if b, err := os.ReadFile(path); err == nil {
		if c, err := tls.X509KeyPair(b, b); err == nil && c.Leaf != nil && time.Until(c.Leaf.NotAfter) > webCertRenew && time.Now().After(c.Leaf.NotBefore) {
			return &c, nil
		}
	}
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return nil, err
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 120))
	if err != nil {
		return nil, err
	}
	now := time.Now()
	leaf := &x509.Certificate{
		SerialNumber: serial, Subject: pkix.Name{CommonName: "mtty Remote"}, DNSNames: []string{"mtty.local", "localhost"},
		NotBefore: now.Add(-time.Hour), NotAfter: now.Add(webCertLife), KeyUsage: x509.KeyUsageDigitalSignature,
		ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}, BasicConstraintsValid: true,
	}
	der, err := x509.CreateCertificate(rand.Reader, leaf, leaf, &key.PublicKey, key)
	if err != nil {
		return nil, err
	}
	raw, err := x509.MarshalPKCS8PrivateKey(key)
	if err != nil {
		return nil, err
	}
	b := append(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: raw})...)
	if err := writeAtomicFile(path, b, 0o600); err != nil {
		return nil, err
	}
	c, err := tls.X509KeyPair(b, b)
	return &c, err
}

// webPrint is the start of the SHA-256 of the certificate, as a browser shows it.
func webPrint(c *tls.Certificate) string {
	sum := sha256.Sum256(c.Certificate[0])
	return strings.ReplaceAll(fmt.Sprintf("% X", sum[:8]), " ", ":")
}

func (w *WebServer) certPath() string { return filepath.Join(w.h.configDir, "web-cert.pem") }

// webSplit takes TLS and plain http on one port: the first byte tells them apart. http.Server then sees a *tls.Conn or a plain one.
type webSplit struct {
	net.Listener
	conf  *tls.Config
	ready chan net.Conn
	done  chan struct{}
	once  sync.Once
	err   error
}

func newWebSplit(ln net.Listener, cert *tls.Certificate) *webSplit {
	s := &webSplit{Listener: ln, ready: make(chan net.Conn), done: make(chan struct{}),
		conf: &tls.Config{Certificates: []tls.Certificate{*cert}, MinVersion: tls.VersionTLS12, NextProtos: []string{"http/1.1"}}}
	go s.run()
	return s
}

func (s *webSplit) run() {
	slots := make(chan struct{}, webPeeks)
	for {
		c, err := s.Listener.Accept()
		if err != nil {
			if ne, ok := err.(net.Error); ok && ne.Timeout() || strings.Contains(err.Error(), "too many open files") {
				time.Sleep(100 * time.Millisecond)
				continue
			}
			s.err = err
			s.once.Do(func() { close(s.done) })
			return
		}
		select {
		case slots <- struct{}{}:
		default:
			_ = c.Close()
			continue
		}
		go func() {
			defer func() { <-slots }()
			first := make([]byte, 1)
			_ = c.SetReadDeadline(time.Now().Add(webPeekTime))
			if _, err := c.Read(first); err != nil {
				_ = c.Close()
				return
			}
			_ = c.SetReadDeadline(time.Time{})
			var out net.Conn = &peekedConn{Conn: c, first: first}
			if first[0] == 0x16 { // a TLS handshake
				out = tls.Server(out, s.conf)
			}
			select {
			case s.ready <- out:
			case <-s.done:
				_ = c.Close()
			}
		}()
	}
}

func (s *webSplit) Accept() (net.Conn, error) {
	select {
	case c := <-s.ready:
		return c, nil
	case <-s.done:
		return nil, s.err
	}
}

type peekedConn struct {
	net.Conn
	first []byte
}

func (c *peekedConn) Read(b []byte) (int, error) {
	if len(c.first) > 0 && len(b) > 0 {
		n := copy(b, c.first)
		c.first = c.first[n:]
		return n, nil
	}
	return c.Conn.Read(b)
}

// webHomeNames end the names of home networks, routers and the tailnet. Nobody can buy one of them.
var webHomeNames = []string{".local", ".lan", ".home", ".home.arpa", ".internal", ".localdomain", ".fritz.box", ".ts.net"}

// webHostOK is false for a name of the internet: a page there could point its name at this phone (DNS rebinding).
func webHostOK(host string) bool {
	name := host
	if h, _, err := net.SplitHostPort(host); err == nil {
		name = h
	}
	name = strings.ToLower(strings.TrimSuffix(strings.Trim(name, "[]"), "."))
	if _, err := netip.ParseAddr(name); err == nil {
		return webNear(name)
	}
	return name != "" && (!strings.Contains(name, ".") || slices.ContainsFunc(webHomeNames, func(s string) bool { return strings.HasSuffix(name, s) }))
}

func webLoopback(addr string) bool {
	ap, err := netip.ParseAddrPort(addr)
	return err == nil && ap.Addr().Unmap().IsLoopback()
}
