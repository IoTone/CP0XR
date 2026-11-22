//go:build !linux

package main

import (
	"errors"
	"time"
)

type bleBeacon struct{}

func startBLE(string, time.Duration) (*bleBeacon, error) {
	return nil, errors.New("BLE beacon is only built for Linux (BlueZ)")
}

func (b *bleBeacon) Rearm() error { return nil }
func (b *bleBeacon) Stop()        {}
