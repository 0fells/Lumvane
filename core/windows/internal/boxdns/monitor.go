package boxdns

import (
	"fmt"

	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/control"
	logger2 "github.com/sagernet/sing/common/logger"
)

var DnsManagerInstance *DnsManager

type DnsManager struct {
	Monitor  tun.DefaultInterfaceMonitor
	dnsState systemDNSState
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
	manager := &DnsManager{Monitor: monitor}
	monitor.RegisterCallback(manager.HandleSystemDNS)
	if err = updates.Start(); err != nil {
		return fmt.Errorf("start network update monitor: %w", err)
	}
	if err = monitor.Start(); err != nil {
		_ = updates.Close()
		return fmt.Errorf("start default interface monitor: %w", err)
	}
	DnsManagerInstance = manager
	return nil
}

func DefaultInterface() *control.Interface {
	if DnsManagerInstance == nil || DnsManagerInstance.Monitor == nil {
		return nil
	}
	return DnsManagerInstance.Monitor.DefaultInterface()
}
