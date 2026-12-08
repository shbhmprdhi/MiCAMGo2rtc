package main

import (
	"bytes"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"os"
	"time"

	"github.com/AlexxIT/go2rtc/internal/app"
)

// A dedicated private filesystem socket carries the initial versioned frame
// (including the per-engine media ticket) and durable YAML-write acknowledgements.
// The ticket is never included in the persisted YAML or the process environment.
func openHomeCamConfig() (net.Conn, string, error) {
	path := os.Getenv("HOMECAM_VAULT_SOCKET")
	if path == "" {
		return nil, "", errors.New("missing private vault socket")
	}
	ln, err := net.ListenUnix("unix", &net.UnixAddr{Name: path, Net: "unix"})
	if err != nil {
		return nil, "", err
	}
	defer ln.Close()
	if err = os.Chmod(path, 0600); err != nil {
		return nil, "", err
	}
	_ = ln.SetDeadline(time.Now().Add(15 * time.Second))
	conn, err := ln.AcceptUnix()
	if err != nil {
		return nil, "", err
	}
	_ = conn.SetDeadline(time.Now().Add(15 * time.Second))
	ticket, data, err := app.ReadHomeCamBootstrap(conn)
	if err == nil {
		err = app.InitHomeCamConfig(data, func(next []byte) error {
			_ = conn.SetDeadline(time.Now().Add(15 * time.Second))
			if err := writeConfigFrame(conn, next); err != nil {
				return err
			}
			var ack [1]byte
			if _, err := io.ReadFull(conn, ack[:]); err != nil {
				return err
			}
			if ack[0] != 1 {
				return errors.New("vault rejected write")
			}
			return conn.SetDeadline(time.Time{})
		})
	}
	clear(data) // InitHomeCamConfig retains its own RAM copy.
	if err != nil {
		conn.Close()
		return nil, "", err
	}
	if _, err = conn.Write([]byte{1}); err != nil {
		conn.Close()
		return nil, "", err
	}
	_ = conn.SetDeadline(time.Time{})
	return conn, ticket, nil
}

func writeConfigFrame(w io.Writer, b []byte) error {
	if len(b) > app.HomeCamMaxConfig {
		return errors.New("configuration too large")
	}
	if err := binary.Write(w, binary.BigEndian, uint32(len(b))); err != nil {
		return err
	}
	_, err := io.Copy(w, bytes.NewReader(b))
	return err
}
