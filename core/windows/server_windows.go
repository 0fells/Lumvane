package main

import (
	"LumvaneCore/gen"
	"LumvaneCore/internal/boxdns"
	"context"
	"encoding/json"
	"errors"
	"slices"

	"github.com/sagernet/sing-box/option"
)

func hasSystemDNSListener(config string) bool {
	var options struct {
		Inbounds []struct {
			Tag        string             `json:"tag"`
			Type       string             `json:"type"`
			Listen     string             `json:"listen"`
			ListenPort uint16             `json:"listen_port"`
			Network    option.NetworkList `json:"network"`
		} `json:"inbounds"`
		Route struct {
			Rules []map[string]json.RawMessage `json:"rules"`
		} `json:"route"`
	}
	if err := json.Unmarshal([]byte(config), &options); err != nil {
		return false
	}

	if len(options.Route.Rules) == 0 {
		return false
	}
	rule := options.Route.Rules[0]
	if len(rule) != 2 || string(rule["action"]) != `"hijack-dns"` ||
		string(rule["inbound"]) != `"hijack-dns"` {
		return false
	}
	for _, inbound := range options.Inbounds {
		if inbound.Tag != "hijack-dns" || inbound.Type != "direct" || inbound.ListenPort != 53 ||
			(inbound.Listen != "127.1.1.1" && inbound.Listen != "0.0.0.0") {
			continue
		}
		networks := inbound.Network.Build()
		if !slices.Contains(networks, "udp") || !slices.Contains(networks, "tcp") {
			continue
		}
		return true
	}
	return false
}

func (s *server) SetSystemDNS(ctx context.Context, in *gen.SetSystemDNSRequest) (*gen.EmptyResp, error) {
	lifecycleMu.Lock()
	defer lifecycleMu.Unlock()
	if !in.GetClear() && (currentBox() == nil || !s.systemDNSListener) {
		return nil, errors.New("System DNS requires a running profile with DNS hijack on port 53")
	}
	err := boxdns.DnsManagerInstance.SetSystemDNS(nil, in.GetClear())
	if err != nil {
		return nil, err
	}

	return &gen.EmptyResp{}, nil
}
