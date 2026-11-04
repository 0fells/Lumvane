package wireguard

import "testing"

func TestAmnezia31GenerateIpcLines(t *testing.T) {
	lines, err := (&AmneziaWGOptions{
		MaxHandshakeAttempts: "20",
		RandomTrailers:       true,
		DisableCookies:       true,
	}).GenerateIpcLines()
	if err != nil {
		t.Fatal(err)
	}
	if expected := "\nmax_handshake_attempts=20\nrandom_trailers=1\ndisable_cookies=1"; lines != expected {
		t.Fatalf("unexpected enabled AWG 3.1 UAPI lines: %q", lines)
	}

	lines, err = (&AmneziaWGOptions{}).GenerateIpcLines()
	if err != nil {
		t.Fatal(err)
	}
	if expected := "\nrandom_trailers=0\ndisable_cookies=0"; lines != expected {
		t.Fatalf("unexpected disabled AWG 3.1 UAPI lines: %q", lines)
	}
}
