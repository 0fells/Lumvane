package boxdns

import (
	"context"
	"fmt"
	"time"

	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/control"
	logger2 "github.com/sagernet/sing/common/logger"
	"golang.org/x/sys/windows"
)

var DnsManagerInstance *DnsManager

type DnsManager struct {
	Monitor        tun.DefaultInterfaceMonitor
	dnsState       systemDNSState
	privileged     bool
	cancelRecovery context.CancelFunc
}

func Start() error {
	if DnsManagerInstance != nil {
		return nil
	}
	logger := logger2.NOP()
	updates, err := tun.NewNetworkUpdateMonitor(logger)
	if err != nil {
		return fmt.Errorf("create network update monitor: %w", err)
	}
	monitor, err := tun.NewDefaultInterfaceMonitor(updates, logger, tun.DefaultInterfaceMonitorOptions{
		InterfaceFinder: control.NewDefaultInterfaceFinder(),
	})
	if err != nil {
		return fmt.Errorf("create default interface monitor: %w", err)
	}
	manager := &DnsManager{
		Monitor:    monitor,
		privileged: windows.GetCurrentProcessToken().IsElevated(),
		dnsState: systemDNSState{
			acquire:  acquireSystemDNSOwnership,
			discover: markedDNSInterfaces,
		},
	}
	monitor.RegisterCallback(manager.HandleSystemDNS)
	if err = updates.Start(); err != nil {
		return fmt.Errorf("start network update monitor: %w", err)
	}
	if err = monitor.Start(); err != nil {
		_ = updates.Close()
		return fmt.Errorf("start default interface monitor: %w", err)
	}
	if manager.privileged {
		ctx, cancel := context.WithCancel(context.Background())
		manager.cancelRecovery = cancel
		go manager.recoverAbandonedDNS(ctx)
	}
	DnsManagerInstance = manager
	return nil
}

func (d *DnsManager) recoverAbandonedDNS(ctx context.Context) {
	ticker := time.NewTicker(10 * time.Second)
	defer ticker.Stop()
	for {
		d.HandleSystemDNS(nil, 0)
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
	}
}

func Shutdown() error {
	d := DnsManagerInstance
	if d == nil || !d.privileged {
		return nil
	}
	d.cancelRecovery()
	return d.dnsState.shutdown(d.restoreSystemDNS)
}

func DefaultInterface() *control.Interface {
	if DnsManagerInstance == nil || DnsManagerInstance.Monitor == nil {
		return nil
	}
	return DnsManagerInstance.Monitor.DefaultInterface()
}
