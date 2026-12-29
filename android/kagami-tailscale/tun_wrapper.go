// SPDX-License-Identifier: BSD-3-Clause

package kagamitunnel

import (
	"errors"
	"os"
	"sync"

	"github.com/tailscale/wireguard-go/tun"
)

// dynamicTun implements wireguard-go's tun.Device while allowing the underlying
// Android VpnService TUN file descriptor to be attached or replaced at runtime
// once Tailscale assigns the node's 100.x.x.x IPv4 address.
type dynamicTun struct {
	mu      sync.Mutex
	dev     tun.Device
	mtu     int
	events  chan tun.Event
	readyCh chan struct{}
	closeCh chan struct{}
	closed  bool
}

func newDynamicTun(mtu int) *dynamicTun {
	if mtu <= 0 {
		mtu = 1280
	}
	return &dynamicTun{
		mtu:     mtu,
		events:  make(chan tun.Event, 8),
		readyCh: make(chan struct{}),
		closeCh: make(chan struct{}),
	}
}

func (d *dynamicTun) SetFd(fd int) error {
	if fd < 0 {
		return errors.New("invalid tun fd")
	}
	newDev, _, err := tun.CreateUnmonitoredTUNFromFD(fd)
	if err != nil {
		return err
	}

	d.mu.Lock()
	if d.closed {
		d.mu.Unlock()
		_ = newDev.Close()
		return os.ErrClosed
	}
	oldDev := d.dev
	d.dev = newDev
	oldReady := d.readyCh
	d.readyCh = make(chan struct{})
	close(oldReady)
	d.mu.Unlock()

	if oldDev != nil {
		_ = oldDev.Close()
	}

	select {
	case d.events <- tun.EventUp:
	default:
	}
	return nil
}

func (d *dynamicTun) ClearTun() {
	d.mu.Lock()
	oldDev := d.dev
	d.dev = nil
	d.mu.Unlock()
	if oldDev != nil {
		_ = oldDev.Close()
	}
}

func (d *dynamicTun) File() *os.File {
	return nil
}

func (d *dynamicTun) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	for {
		d.mu.Lock()
		if d.closed {
			d.mu.Unlock()
			return 0, os.ErrClosed
		}
		dev := d.dev
		ready := d.readyCh
		d.mu.Unlock()

		if dev == nil {
			select {
			case <-ready:
				continue
			case <-d.closeCh:
				return 0, os.ErrClosed
			}
		}

		n, err := dev.Read(bufs, sizes, offset)
		if err != nil {
			d.mu.Lock()
			closed := d.closed
			replaced := d.dev != dev
			d.mu.Unlock()
			if closed {
				return 0, os.ErrClosed
			}
			if replaced {
				continue
			}
			// Underlying fd closed during reconnect; detach and wait for next SetFd.
			d.mu.Lock()
			if d.dev == dev {
				d.dev = nil
			}
			d.mu.Unlock()
			continue
		}
		return n, nil
	}
}

func (d *dynamicTun) Write(bufs [][]byte, offset int) (int, error) {
	d.mu.Lock()
	if d.closed {
		d.mu.Unlock()
		return 0, os.ErrClosed
	}
	dev := d.dev
	d.mu.Unlock()

	if dev == nil {
		return len(bufs), nil
	}
	return dev.Write(bufs, offset)
}

func (d *dynamicTun) MTU() (int, error) {
	return d.mtu, nil
}

func (d *dynamicTun) Name() (string, error) {
	return "tun0", nil
}

func (d *dynamicTun) Events() <-chan tun.Event {
	return d.events
}

func (d *dynamicTun) Close() error {
	d.mu.Lock()
	if d.closed {
		d.mu.Unlock()
		return nil
	}
	d.closed = true
	dev := d.dev
	d.dev = nil
	close(d.closeCh)
	close(d.events)
	d.mu.Unlock()

	if dev != nil {
		return dev.Close()
	}
	return nil
}

func (d *dynamicTun) BatchSize() int {
	return 1
}
