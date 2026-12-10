package main

import (
	"LumvaneCore/gen"
	"context"
	"fmt"
	"testing"
)

func TestSystemDNSNeedsRunningProfile(t *testing.T) {
	s := &server{systemDNSListener: true}
	if _, err := s.SetSystemDNS(context.Background(), &gen.SetSystemDNSRequest{}); err == nil ||
		err.Error() != "System DNS requires a running profile with DNS hijack on port 53" {
		t.Fatalf("expected a listener error before touching system DNS: %v", err)
	}
}

func TestSystemDNSListenerExpectsBothProtocolsOnWindowsResolverPort(t *testing.T) {
	for _, tt := range []struct {
		name        string
		listen      string
		port        int
		extra       string
		rules       string
		shouldMatch bool
	}{
		{"loopback", "127.1.1.1", 53, "", `{"inbound":"hijack-dns","action":"hijack-dns"}`, true},
		{"lan wildcard", "0.0.0.0", 53, "", `{"inbound":"hijack-dns","action":"hijack-dns"}`, true},
		{"another loopback", "127.0.0.1", 53, "", `{"inbound":"hijack-dns","action":"hijack-dns"}`, false},
		{"wrong port", "127.1.1.1", 5553, "", `{"inbound":"hijack-dns","action":"hijack-dns"}`, false},
		{"tcp only", "127.1.1.1", 53, `,"network":"tcp"`, `{"inbound":"hijack-dns","action":"hijack-dns"}`, false},
		{"udp only", "127.1.1.1", 53, `,"network":"udp"`, `{"inbound":"hijack-dns","action":"hijack-dns"}`, false},
		{"wrong inbound", "127.1.1.1", 53, "", `{"inbound":"tun-in","action":"hijack-dns"}`, false},
		{"rejected first", "127.1.1.1", 53, "", `{"action":"reject"},{"inbound":"hijack-dns","action":"hijack-dns"}`, false},
		{"conditional rule", "127.1.1.1", 53, "", `{"inbound":"hijack-dns","protocol":"dns","action":"hijack-dns"}`, false},
	} {
		t.Run(tt.name, func(t *testing.T) {
			config := fmt.Sprintf(`{"inbounds":[{"type":"direct","tag":"hijack-dns","listen":%q,"listen_port":%d%s}],"route":{"rules":[%s]}}`,
				tt.listen, tt.port, tt.extra, tt.rules)
			if hasSystemDNSListener(config) != tt.shouldMatch {
				t.Fatalf("unexpected listener check for config %s", config)
			}
		})
	}
}
