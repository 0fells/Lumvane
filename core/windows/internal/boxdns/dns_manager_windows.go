package boxdns

import (
	"LumvaneCore/internal/boxdns/winipcfg"
	"encoding/binary"
	"errors"
	"log"
	"net/netip"
	"strings"

	"github.com/gofrs/uuid/v5"
	"github.com/sagernet/sing/common/control"
	E "github.com/sagernet/sing/common/exceptions"
	"github.com/sagernet/sing/common/windnsapi"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

const (
	nameServerRegistryKey = "NameServer"
	localAddr             = "127.1.1.1"
	dhcpMarkAddr          = "127.1.2.3"
	setMarkAddr           = "127.3.2.1"
)

func (d *DnsManager) HandleSystemDNS(ifc *control.Interface, flag int) {
	if d == nil || !d.privileged {
		return
	}
	if err := d.dnsState.reconcile(ifc, nil, d.setSystemDNS, d.restoreSystemDNS); err != nil {
		log.Println("[HandleSystemDNS]", err)
	}
}

func markedDNSInterfaces() ([]control.Interface, error) {
	flags := winipcfg.GAAFlagIncludeAllInterfaces | winipcfg.GAAFlagSkipUnicast |
		winipcfg.GAAFlagSkipAnycast | winipcfg.GAAFlagSkipMulticast
	adapters, err := winipcfg.GetAdaptersAddresses(windows.AF_INET, flags)
	if errors.Is(err, windows.ERROR_NO_DATA) {
		return nil, nil
	}
	if err != nil {
		return nil, E.Cause(err, "find interfaces with previous system DNS")
	}
	var marked []control.Interface
	for _, adapter := range adapters {
		if adapter.IfIndex == 0 {
			continue
		}
		for server := adapter.FirstDNSServerAddress; server != nil; server = server.Next {
			addr := server.Address.IP().String()
			if addr == dhcpMarkAddr || addr == setMarkAddr {
				marked = append(marked, control.Interface{Index: int(adapter.IfIndex), Name: adapter.FriendlyName()})
				break
			}
		}
	}
	return marked, nil
}

func (d *DnsManager) getInterfaceGuid(ifc control.Interface) (string, error) {
	if d.Monitor == nil {
		return "", E.New("No Dns Manager, you may need to restart Lumvane")
	}
	index := ifc.Index
	u, err := ifcIdxtoUUID(index)
	if err != nil {
		return "", err
	}
	guidStr := "{" + u.String() + "}"

	return guidStr, nil
}

func ifcIdxtoUUID(index int) (*uuid.UUID, error) {
	luid, err := winipcfg.LUIDFromIndex(uint32(index))
	if err != nil {
		log.Println("Could not get luid from index")
		return nil, err
	}
	guid, err := luid.GUID()
	if err != nil {
		log.Println("Could not get guid from luid")
		return nil, err
	}
	data1 := make([]byte, 4)
	data2 := make([]byte, 2)
	data3 := make([]byte, 2)
	binary.LittleEndian.PutUint32(data1, guid.Data1)
	binary.LittleEndian.PutUint16(data2, guid.Data2)
	binary.LittleEndian.PutUint16(data3, guid.Data3)
	u, _ := uuid.FromBytes([]byte{
		data1[3], data1[2], data1[1], data1[0],
		data2[1], data2[0],
		data3[1], data3[0],
		guid.Data4[0], guid.Data4[1], guid.Data4[2], guid.Data4[3],
		guid.Data4[4], guid.Data4[5], guid.Data4[6], guid.Data4[7],
	})
	return &u, nil
}

func (d *DnsManager) isIfcDNSDhcp(ifc control.Interface) (dhcp bool, err error) {
	if d == nil {
		log.Println("No DnsManager, you may need to restart Lumvane")
		return false, E.New("No Dns Manager, you may need to restart Lumvane")
	}

	luid, err := winipcfg.LUIDFromIndex(uint32(ifc.Index))
	if err != nil {
		log.Println("[isIfcDNSDhcp] failed to get luid from index:", err)
		return
	}

	dnsServers, err := luid.DNS()
	if err != nil {
		log.Println("[isIfcDNSDhcp] failed to get luid dns servers:", err)
		return
	}
	for _, server := range dnsServers {
		if server.String() == dhcpMarkAddr {
			return true, nil
		}
	}

	guidStr, err := d.getInterfaceGuid(ifc)
	if err != nil {
		return false, err
	}

	key, err := registry.OpenKey(registry.LOCAL_MACHINE, `SYSTEM\CurrentControlSet\Services\Tcpip\Parameters\Interfaces\`+guidStr, registry.QUERY_VALUE)
	if err != nil {
		log.Println("getNameServersForInterface OpenKey:", err)
		return false, err
	}
	defer key.Close()

	if manualNSs, _, err := key.GetStringValue(nameServerRegistryKey); err == nil {
		if len(strings.TrimSpace(manualNSs)) > 0 {
			return false, nil
		}
	}

	return true, nil
}

func (d *DnsManager) restoreSystemDNS(ifx control.Interface) error {
	luid, err := winipcfg.LUIDFromIndex(uint32(ifx.Index))
	if err != nil {
		return E.Cause(err, "resolve DNS interface")
	}
	dnsServers, err := luid.DNS()
	if err != nil {
		return E.Cause(err, "read interface DNS")
	}
	isDhcp, wasSet := false, false
	var servers []netip.Addr
	for _, server := range dnsServers {
		if server.String() == setMarkAddr || server.String() == dhcpMarkAddr {
			isDhcp, wasSet = server.String() == dhcpMarkAddr, true
			continue
		}
		servers = append(servers, server)
	}
	if !wasSet {
		return nil
	}
	if len(servers) > 0 && servers[0].String() == localAddr {
		servers = servers[1:]
	}
	if isDhcp {
		servers = nil
	}
	if err = luid.SetDNS(winipcfg.AddressFamily(windows.AF_INET), servers, nil); err != nil {
		return E.Cause(err, "restore interface DNS")
	}
	_ = windnsapi.FlushResolverCache()
	log.Println("[restoreSystemDNS] Local DNS Server removed for:", ifx.Name)
	return nil
}

func (d *DnsManager) setSystemDNS(ifx control.Interface) error {
	luid, err := winipcfg.LUIDFromIndex(uint32(ifx.Index))
	if err != nil {
		return E.Cause(err, "resolve DNS interface")
	}
	dnsServers, err := luid.DNS()
	if err != nil {
		return E.Cause(err, "read interface DNS")
	}
	wasSet, wasDHCP := false, false
	var servers []netip.Addr
	for _, server := range dnsServers {
		if server.String() == setMarkAddr || server.String() == dhcpMarkAddr {
			wasSet, wasDHCP = true, server.String() == dhcpMarkAddr
			continue
		}
		servers = append(servers, server)
	}
	if wasSet && len(servers) > 0 && servers[0].String() == localAddr {
		servers = servers[1:]
	}
	dhcp, err := d.isIfcDNSDhcp(ifx)
	if err != nil {
		return E.Cause(err, "read interface DNS mode")
	}
	servers = append([]netip.Addr{netip.MustParseAddr(localAddr)}, servers...)
	marker := setMarkAddr
	if dhcp || wasDHCP {
		marker = dhcpMarkAddr
	}
	servers = append(servers, netip.MustParseAddr(marker))
	if err = luid.SetDNSAtomic(winipcfg.AddressFamily(windows.AF_INET), servers); err != nil {
		if errors.Is(err, windows.ERROR_PROC_NOT_FOUND) {
			return E.New("This Windows version does not support safe system DNS updates")
		}
		return E.Cause(err, "set interface DNS")
	}
	_ = windnsapi.FlushResolverCache()
	log.Println("[setSystemDNS] Local DNS Server added for:", ifx.Name)
	return nil
}

func (d *DnsManager) SetSystemDNS(ifc *control.Interface, clear bool) error {
	if d == nil {
		return E.New("No DNS manager, restart Lumvane")
	}
	if !d.privileged {
		return E.New("Administrator privileges are required to manage system DNS")
	}
	if ifc == nil && d.Monitor != nil {
		ifc = d.Monitor.DefaultInterface()
	}
	enabled := !clear
	return d.dnsState.reconcile(ifc, &enabled, d.setSystemDNS, d.restoreSystemDNS)
}

func (d *DnsManager) ClearOwnedSystemDNS() error {
	if d == nil || !d.privileged {
		return nil
	}
	return d.dnsState.clearOwned(DefaultInterface(), d.restoreSystemDNS)
}
