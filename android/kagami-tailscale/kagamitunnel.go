// SPDX-License-Identifier: BSD-3-Clause

package kagamitunnel

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync"

	_ "golang.org/x/mobile/bind"

	"tailscale.com/ipn"
	"tailscale.com/ipn/ipnlocal"
	"tailscale.com/ipn/store"
	"tailscale.com/net/netmon"
	"tailscale.com/net/netns"
	"tailscale.com/tsd"
	"tailscale.com/types/logid"
	"tailscale.com/wgengine"
	"tailscale.com/wgengine/router"
)

// PlatformHost is implemented on the Android Kotlin side by KagamiTailscaleVpnService.
type PlatformHost interface {
	ProtectSocket(fd int32) bool
	OpenTun(selfIp string, mtu int32) int32
	OnStateChanged(state string, authUrl string, selfIp string)
	Log(msg string)
}

type androidIfaceJSON struct {
	Name  string   `json:"name"`
	Index int      `json:"index"`
	MTU   int      `json:"mtu"`
	Up    bool     `json:"up"`
	Loop  bool     `json:"loopback"`
	Addrs []string `json:"addrs"`
}

type PeerStatus struct {
	Name    string `json:"name"`
	DNSName string `json:"dnsName"`
	IP      string `json:"ip"`
	Online  bool   `json:"online"`
	OS      string `json:"os"`
}

type TunnelStatus struct {
	State    string       `json:"state"`
	AuthURL  string       `json:"authUrl"`
	SelfIP   string       `json:"selfIp"`
	SelfName string       `json:"selfName"`
	Tailnet  string       `json:"tailnet"`
	Peers    []PeerStatus `json:"peers"`
}

var (
	globalMu      sync.Mutex
	activeTunnel  *tunnelInstance
	ifaceMu       sync.RWMutex
	cachedIfaces  []netmon.Interface
	ifaceGetterOn sync.Once
)

type tunnelInstance struct {
	mu           sync.Mutex
	host         PlatformHost
	dynTun       *dynamicTun
	backend      *ipnlocal.LocalBackend
	sys          *tsd.System
	stateStr     string
	authURL      string
	selfIP       string
	currentTunIP string
	stopped      bool
}

func registerInterfaceGetterOnce() {
	ifaceGetterOn.Do(func() {
		netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) {
			ifaceMu.RLock()
			defer ifaceMu.RUnlock()
			if len(cachedIfaces) > 0 {
				out := make([]netmon.Interface, len(cachedIfaces))
				copy(out, cachedIfaces)
				return out, nil
			}
			// Fallback minimal loopback interface so netmon never panics before Kotlin pushes interfaces.
			return []netmon.Interface{
				{
					Interface: &net.Interface{
						Index: 1,
						MTU:   65536,
						Name:  "lo",
						Flags: net.FlagUp | net.FlagLoopback,
					},
					AltAddrs: []net.Addr{&net.IPNet{IP: net.IPv4(127, 0, 0, 1), Mask: net.CIDRMask(8, 32)}},
				},
			}, nil
		})
	})
}

// UpdateInterfaces updates the network interface list from Android's NetworkInterface API.
func UpdateInterfaces(interfacesJSON string) {
	var parsed []androidIfaceJSON
	if err := json.Unmarshal([]byte(interfacesJSON), &parsed); err != nil {
		return
	}
	var list []netmon.Interface
	for _, it := range parsed {
		var flags net.Flags
		if it.Up {
			flags |= net.FlagUp | net.FlagRunning
		}
		if it.Loop {
			flags |= net.FlagLoopback
		}
		var addrs []net.Addr
		for _, cidr := range it.Addrs {
			ip, ipNet, err := net.ParseCIDR(cidr)
			if err == nil {
				addrs = append(addrs, &net.IPNet{IP: ip, Mask: ipNet.Mask})
			}
		}
		mtu := it.MTU
		if mtu <= 0 {
			mtu = 1500
		}
		list = append(list, netmon.Interface{
			Interface: &net.Interface{
				Index: it.Index,
				MTU:   mtu,
				Name:  it.Name,
				Flags: flags,
			},
			AltAddrs: addrs,
		})
	}
	ifaceMu.Lock()
	cachedIfaces = list
	ifaceMu.Unlock()

	globalMu.Lock()
	inst := activeTunnel
	globalMu.Unlock()
	if inst != nil && inst.sys != nil {
		if nm, ok := inst.sys.NetMon.GetOK(); ok && nm != nil {
			nm.InjectEvent()
		}
		inst.mu.Lock()
		tunActive := inst.currentTunIP != "" && !inst.stopped
		backend := inst.backend
		inst.mu.Unlock()
		if tunActive && backend != nil {
			go func() { _ = backend.DebugRebind() }()
		}
	}
}

// Start starts the embedded Tailscale backend and connects via Android VpnService.
func Start(dataDir string, authKey string, hostname string, host PlatformHost) error {
	if host == nil {
		return errors.New("host callback is required")
	}
	if dataDir == "" {
		return errors.New("dataDir is required")
	}

	Stop()

	if err := os.MkdirAll(dataDir, 0700); err != nil {
		return err
	}
	logsDir := filepath.Join(dataDir, "logs")
	tmpDir := filepath.Join(dataDir, "tmp")
	_ = os.MkdirAll(logsDir, 0700)
	_ = os.MkdirAll(tmpDir, 0700)
	_ = os.Setenv("TS_LOGS_DIR", logsDir)
	_ = os.Setenv("TMPDIR", tmpDir)
	_ = os.Setenv("HOME", dataDir)

	registerInterfaceGetterOnce()

	logf := func(format string, args ...any) {
		msg := fmt.Sprintf(format, args...)
		log.Print(msg)
		host.Log(msg)
	}

	netns.SetAndroidProtectFunc(func(fd int) error {
		if !host.ProtectSocket(int32(fd)) {
			// Match official tailscale-android: protect() can return false before
			// VpnService.Builder.establish() completes or on certain OEM kernels.
			// Never abort socket creation; we call DebugRebind() once the TUN is up.
			host.Log(fmt.Sprintf("[warn] VpnService.protect(%d) returned false", fd))
		}
		return nil
	})

	sys := new(tsd.System)
	netMon, err := netmon.New(logf)
	if err != nil {
		return fmt.Errorf("netmon.New: %w", err)
	}
	sys.Set(netMon)

	dynTun := newDynamicTun(1280)
	rtr := router.NewFake(logf)

	eng, err := wgengine.NewUserspaceEngine(logf, wgengine.Config{
		Tun:           dynTun,
		Router:        rtr,
		NetMon:        netMon,
		HealthTracker: sys.HealthTracker(),
		Metrics:       sys.UserMetricsRegistry(),
		SetSubsystem:  sys.Set,
	})
	if err != nil {
		_ = dynTun.Close()
		return fmt.Errorf("wgengine.NewUserspaceEngine: %w", err)
	}
	sys.Set(eng)
	if w, ok := sys.Tun.GetOK(); ok && w != nil {
		w.Start()
	}

	statePath := filepath.Join(dataDir, "tailscale.state")
	st, err := store.New(logf, statePath)
	if err != nil {
		eng.Close()
		return fmt.Errorf("store.New: %w", err)
	}
	sys.Set(st)

	var lid logid.PublicID
	lb, err := ipnlocal.NewLocalBackend(logf, lid, sys, 0)
	if err != nil {
		eng.Close()
		return fmt.Errorf("NewLocalBackend: %w", err)
	}

	inst := &tunnelInstance{
		host:     host,
		dynTun:   dynTun,
		backend:  lb,
		sys:      sys,
		stateStr: "Starting",
	}

	lb.SetNotifyCallback(func(n ipn.Notify) {
		inst.handleNotify(n)
	})

	prefs := ipn.NewPrefs()
	prefs.WantRunning = true
	prefs.CorpDNS = false
	if hostname != "" {
		prefs.Hostname = hostname
	} else {
		prefs.Hostname = "kagami4x-android"
	}

	opts := ipn.Options{
		UpdatePrefs: prefs,
		AuthKey:     strings.TrimSpace(authKey),
	}
	if err := lb.Start(opts); err != nil {
		lb.Shutdown()
		return fmt.Errorf("backend.Start: %w", err)
	}

	globalMu.Lock()
	activeTunnel = inst
	globalMu.Unlock()

	if strings.TrimSpace(authKey) == "" {
		st := lb.State()
		if st == ipn.NeedsLogin {
			lb.StartLoginInteractive(context.Background())
		}
	}

	host.OnStateChanged(inst.stateStr, inst.authURL, inst.selfIP)
	return nil
}

func (inst *tunnelInstance) handleNotify(n ipn.Notify) {
	inst.mu.Lock()
	if inst.stopped {
		inst.mu.Unlock()
		return
	}

	changed := false
	if n.State != nil {
		inst.stateStr = n.State.String()
		changed = true
	}
	if n.BrowseToURL != nil && *n.BrowseToURL != "" {
		inst.authURL = *n.BrowseToURL
		changed = true
	}

	var needTunIP string
	if n.NetMap != nil && n.NetMap.SelfNode.Valid() {
		addrs := n.NetMap.SelfNode.Addresses()
		for i := 0; i < addrs.Len(); i++ {
			a := addrs.At(i).Addr()
			if a.Is4() {
				ipStr := a.String()
				if ipStr != inst.selfIP {
					inst.selfIP = ipStr
					changed = true
				}
				if ipStr != inst.currentTunIP {
					needTunIP = ipStr
				}
				break
			}
		}
	}

	stateStr := inst.stateStr
	authURL := inst.authURL
	selfIP := inst.selfIP
	host := inst.host
	inst.mu.Unlock()

	if needTunIP != "" {
		fd := host.OpenTun(needTunIP, 1280)
		if fd >= 0 {
			if err := inst.dynTun.SetFd(int(fd)); err == nil {
				inst.mu.Lock()
				inst.currentTunIP = needTunIP
				inst.mu.Unlock()
				host.Log("Android VPN TUN opened for " + needTunIP)
				go func() {
					if err := inst.backend.DebugRebind(); err != nil {
						host.Log("DebugRebind after TUN open failed: " + err.Error())
					} else {
						host.Log("DebugRebind after TUN open succeeded")
					}
				}()
			} else {
				host.Log("Failed to attach TUN fd: " + err.Error())
			}
		}
	}

	if changed {
		host.OnStateChanged(stateStr, authURL, selfIP)
	}
}

// StartInteractiveLogin triggers interactive browser OAuth login for Tailscale.
func StartInteractiveLogin() error {
	globalMu.Lock()
	inst := activeTunnel
	globalMu.Unlock()
	if inst == nil || inst.backend == nil {
		return errors.New("tunnel not started")
	}
	inst.backend.StartLoginInteractive(context.Background())
	return nil
}

// Logout signs out the current Tailscale node and clears session state.
func Logout() error {
	globalMu.Lock()
	inst := activeTunnel
	globalMu.Unlock()
	if inst == nil || inst.backend == nil {
		return nil
	}
	return inst.backend.Logout(context.Background())
}

// Stop shuts down the Tailscale backend and releases resources.
func Stop() {
	globalMu.Lock()
	inst := activeTunnel
	activeTunnel = nil
	globalMu.Unlock()

	if inst == nil {
		return
	}
	inst.mu.Lock()
	inst.stopped = true
	inst.mu.Unlock()

	if inst.backend != nil {
		inst.backend.Shutdown()
	}
	if inst.dynTun != nil {
		_ = inst.dynTun.Close()
	}
	netns.SetAndroidProtectFunc(nil)
	runtime.GC()
}

// GetStatusJSON returns the current tunnel state, local Tailscale IP, and peer list as JSON.
func GetStatusJSON() string {
	globalMu.Lock()
	inst := activeTunnel
	globalMu.Unlock()

	out := TunnelStatus{
		State: "Stopped",
		Peers: []PeerStatus{},
	}
	if inst == nil || inst.backend == nil {
		b, _ := json.Marshal(out)
		return string(b)
	}

	inst.mu.Lock()
	out.State = inst.stateStr
	out.AuthURL = inst.authURL
	out.SelfIP = inst.selfIP
	inst.mu.Unlock()

	st := inst.backend.Status()
	if st != nil {
		if st.BackendState != "" {
			out.State = st.BackendState
		}
		if st.AuthURL != "" {
			out.AuthURL = st.AuthURL
		}
		if st.CurrentTailnet != nil {
			out.Tailnet = st.CurrentTailnet.Name
		}
		if st.Self != nil {
			out.SelfName = st.Self.HostName
			for _, ip := range st.Self.TailscaleIPs {
				if ip.Is4() {
					out.SelfIP = ip.String()
					break
				}
			}
		}
		for _, peer := range st.Peer {
			var peerIP string
			for _, ip := range peer.TailscaleIPs {
				if ip.Is4() {
					peerIP = ip.String()
					break
				}
			}
			if peerIP == "" {
				continue
			}
			out.Peers = append(out.Peers, PeerStatus{
				Name:    peer.HostName,
				DNSName: strings.TrimSuffix(peer.DNSName, "."),
				IP:      peerIP,
				Online:  peer.Online,
				OS:      peer.OS,
			})
		}
	}

	b, _ := json.Marshal(out)
	return string(b)
}
