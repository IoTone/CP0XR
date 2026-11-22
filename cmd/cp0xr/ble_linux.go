//go:build linux

package main

import (
	"fmt"
	"sync"
	"time"

	"tinygo.org/x/bluetooth"
)

// bleBeacon advertises the CP0XR service and serves the join URL as a
// readable characteristic, for native clients such as a Spectacles Lens that
// cannot use the QR. Advertising runs only for a window at a time, to save
// the Cardputer's battery; Rearm opens a new window.
type bleBeacon struct {
	adv    *bluetooth.Advertisement
	window time.Duration

	mu    sync.Mutex
	timer *time.Timer
	on    bool
}

func startBLE(url string, window time.Duration) (*bleBeacon, error) {
	svc, err := bluetooth.ParseUUID(bleServiceUUID)
	if err != nil {
		return nil, err
	}
	chr, err := bluetooth.ParseUUID(bleURLCharUUID)
	if err != nil {
		return nil, err
	}
	a := bluetooth.DefaultAdapter
	if err := a.Enable(); err != nil {
		return nil, fmt.Errorf("bluetooth: %w", err)
	}
	if err := a.AddService(&bluetooth.Service{
		UUID: svc,
		Characteristics: []bluetooth.CharacteristicConfig{{
			UUID:  chr,
			Value: []byte(url),
			Flags: bluetooth.CharacteristicReadPermission,
		}},
	}); err != nil {
		return nil, fmt.Errorf("bluetooth GATT service: %w", err)
	}
	adv := a.DefaultAdvertisement()
	// No LocalName: on BlueZ it renames the whole adapter. Clients find us by
	// the service UUID instead.
	if err := adv.Configure(bluetooth.AdvertisementOptions{ServiceUUIDs: []bluetooth.UUID{svc}}); err != nil {
		return nil, fmt.Errorf("bluetooth advertisement: %w", err)
	}
	b := &bleBeacon{adv: adv, window: window}
	if err := b.Rearm(); err != nil {
		return nil, err
	}
	return b, nil
}

// Rearm starts advertising (if it is not already) for another window.
func (b *bleBeacon) Rearm() error {
	b.mu.Lock()
	defer b.mu.Unlock()
	if !b.on {
		if err := b.adv.Start(); err != nil {
			return fmt.Errorf("bluetooth advertising: %w", err)
		}
		b.on = true
	}
	if b.timer != nil {
		b.timer.Stop()
	}
	if b.window > 0 {
		b.timer = time.AfterFunc(b.window, func() { b.Stop() })
	}
	return nil
}

// Stop ends advertising. The GATT service stays registered, so a client
// already connected can still read the URL.
func (b *bleBeacon) Stop() {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.timer != nil {
		b.timer.Stop()
		b.timer = nil
	}
	if b.on {
		_ = b.adv.Stop()
		b.on = false
	}
}
