// Town box: Secret Squirrel's message server for a community network, in one small program
// that fits in a router. It holds locked messages it cannot read.
package main

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/pem"
	"flag"
	"fmt"
	"io"
	"log"
	"math/big"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"syscall"
	"time"

	"townbox/internal/qr"
)

var version = "0.6.0"

func main() {
	log.SetFlags(0)
	data := flag.String("data", "/etc/townbox", "folder for the box's key and waiting messages")
	name := flag.String("name", "", "the town's name, shown in the app")
	address := flag.String("address", "", "where phones find this box on the local network, like 192.168.10.1:8470")
	files := flag.String("files", "", "folder for photos and files, on a USB drive. Empty means no files")
	filesMB := flag.Int64("files-mb", 4096, "most space for files, in MB")
	save := flag.Duration("save", 5*time.Minute, "how often to write waiting messages to storage")
	turn := flag.String("turn", "", "call relay addresses, separated by commas. Usually not needed on one network")
	flag.Usage = func() {
		fmt.Fprintf(os.Stderr, "townbox %s\n\n  townbox [options]        run the box\n  townbox [options] join   show the QR code people scan to join\n\n", version)
		flag.PrintDefaults()
	}
	flag.Parse()
	if err := os.MkdirAll(*data, 0o700); err != nil {
		log.Fatal(err)
	}
	cert, pin, err := identity(*data)
	if err != nil {
		log.Fatal("could not read or make this box's key: ", err)
	}
	host, port, err := net.SplitHostPort(*address)
	if err != nil || net.ParseIP(host) == nil {
		log.Fatal("set -address to this box's local address and port, like 192.168.10.1:8470")
	}
	if ip := net.ParseIP(host); !ip.IsPrivate() && !ip.IsLoopback() {
		log.Fatal("-address must be a local one (10.x, 172.16-31.x or 192.168.x). Phones refuse any other")
	}
	if strings.TrimSpace(*name) == "" || len([]rune(*name)) > 40 {
		log.Fatal("set -name to the town's name, up to 40 letters")
	}
	link := joinLink(*name, *address, pin)
	if flag.Arg(0) == "join" {
		if err := showJoin(*data, *name, link); err != nil {
			log.Fatal(err)
		}
		return
	}

	store, err := openStore(*data)
	if err != nil {
		log.Fatal("the saved messages could not be read. Move town.db out of the way to start fresh: ", err)
	}
	stash, err := openFiles(*files, *filesMB<<20, store.Now)
	if err != nil {
		log.Fatal(err)
	}
	box := newBox(store, stash, pin)
	if *turn != "" {
		box.turnURLs = strings.Split(*turn, ",")
		box.turnSecret = os.Getenv("TOWNBOX_TURN_SECRET")
	}
	server := &http.Server{
		Addr:              net.JoinHostPort("", port),
		Handler:           http.MaxBytesHandler(box, fileBody+1024),
		TLSConfig:         &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12},
		ReadHeaderTimeout: 10 * time.Second,
		ReadTimeout:       60 * time.Second,
		WriteTimeout:      longestWait + 30*time.Second,
		IdleTimeout:       90 * time.Second,
		MaxHeaderBytes:    16 << 10,
		// Nothing about who connected is ever written down.
		ErrorLog: log.New(io.Discard, "", 0),
	}
	stop, done := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer done()
	go func() {
		tick := time.NewTicker(*save)
		defer tick.Stop()
		for {
			select {
			case <-tick.C:
				store.Tidy(store.Now())
				if stash != nil {
					stash.tidy()
				}
				if err := store.Save(); err != nil {
					log.Print("could not save: ", err)
				}
			case <-stop.Done():
				server.Close()
				return
			}
		}
	}()
	log.Printf("townbox %s: %s is open at %s", version, *name, *address)
	if err := server.ListenAndServeTLS("", ""); err != nil && err != http.ErrServerClosed {
		store.Save()
		log.Fatal(err)
	}
	if err := store.Save(); err != nil {
		log.Fatal("could not save: ", err)
	}
	log.Print("saved, and stopped")
}

// identity makes the box's key the first time and keeps it. Phones that scanned the QR code
// trust this key and nothing else, so losing the file means everybody scans again.
func identity(folder string) (tls.Certificate, string, error) {
	path := filepath.Join(folder, "box-key.pem")
	raw, err := os.ReadFile(path)
	if os.IsNotExist(err) {
		key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if err != nil {
			return tls.Certificate{}, "", err
		}
		// A router has no clock until it reaches the internet, so the dates are wide open.
		// The phone checks the key, not the dates.
		plain := &x509.Certificate{
			SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "Secret Squirrel town box"},
			NotBefore: time.Unix(0, 0), NotAfter: time.Date(2099, 1, 1, 0, 0, 0, 0, time.UTC),
			KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		}
		der, err := x509.CreateCertificate(rand.Reader, plain, plain, &key.PublicKey, key)
		if err != nil {
			return tls.Certificate{}, "", err
		}
		private, err := x509.MarshalPKCS8PrivateKey(key)
		if err != nil {
			return tls.Certificate{}, "", err
		}
		raw = append(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: private})...)
		if err := os.WriteFile(path, raw, 0o600); err != nil {
			return tls.Certificate{}, "", err
		}
	} else if err != nil {
		return tls.Certificate{}, "", err
	}
	cert, err := tls.X509KeyPair(raw, raw)
	if err != nil {
		return cert, "", err
	}
	leaf, err := x509.ParseCertificate(cert.Certificate[0])
	if err != nil {
		return cert, "", err
	}
	sum := sha256.Sum256(leaf.RawSubjectPublicKeyInfo)
	return cert, base64.RawURLEncoding.EncodeToString(sum[:]), nil
}

func joinLink(name, address, pin string) string {
	return "ss://town?name=" + strings.ReplaceAll(url.QueryEscape(strings.TrimSpace(name)), "+", "%20") + "&at=" + url.QueryEscape(address) + "&key=" + pin
}

func showJoin(folder, name, link string) error {
	code, err := qr.Encode(link, qr.M)
	if err != nil {
		return err
	}
	// Two rows of dots per line of text, with the quiet border scanners need.
	for y := -4; y < code.Size+4; y += 2 {
		for x := -4; x < code.Size+4; x++ {
			top, bottom := code.Black(x, y), code.Black(x, y+1)
			switch {
			case top && bottom:
				fmt.Print(" ")
			case top:
				fmt.Print("▄")
			case bottom:
				fmt.Print("▀")
			default:
				fmt.Print("█")
			}
		}
		fmt.Println()
	}
	path := filepath.Join(folder, "join.png")
	code.Scale = 12
	if err := os.WriteFile(path, code.PNG(), 0o644); err != nil {
		return err
	}
	fmt.Printf("\n%s\n%s\n\nTo print: %s\n", name, link, path)
	return nil
}
