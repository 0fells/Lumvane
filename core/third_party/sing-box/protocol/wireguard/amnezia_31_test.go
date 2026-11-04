package wireguard

import (
	"testing"

	"github.com/sagernet/sing-box/option"
)

func TestAmnezia31OptionMapping(t *testing.T) {
	mapped := mapAmneziaWGOptions(&option.AmneziaWGOptions{RandomTrailers: true, DisableCookies: true})
	if mapped == nil || !mapped.RandomTrailers || !mapped.DisableCookies {
		t.Fatal("AWG 3.1 flags were not mapped to the WireGuard transport")
	}
}
