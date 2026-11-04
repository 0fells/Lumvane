package option

import (
	"encoding/json"
	"testing"
)

func TestAmnezia31JSONOptions(t *testing.T) {
	var endpoint WireGuardEndpointOptions
	data := []byte(`{"amnezia_wg":{"random_trailers":true,"disable_cookies":true}}`)
	if err := json.Unmarshal(data, &endpoint); err != nil {
		t.Fatal(err)
	}
	if endpoint.AmneziaWG == nil || !endpoint.AmneziaWG.RandomTrailers || !endpoint.AmneziaWG.DisableCookies {
		t.Fatal("AWG 3.1 JSON flags were not decoded")
	}
}
