package device

import (
	"bytes"
	"encoding/binary"
	"strings"
	"testing"
)

func newAmnezia31TestDevice() *Device {
	device := new(Device)
	device.log = NewLogger(LogLevelSilent, "")
	var header UintRange
	header.FromUint32(MessageInitiationType, MessageInitiationType)
	device.headers.init.Store(header)
	header.FromUint32(MessageResponseType, MessageResponseType)
	device.headers.response.Store(header)
	header.FromUint32(MessageCookieReplyType, MessageCookieReplyType)
	device.headers.cookie.Store(header)
	header.FromUint32(MessageTransportType, MessageTransportType)
	device.headers.transport.Store(header)
	return device
}

func TestAmnezia31UAPIBooleanRoundTrip(t *testing.T) {
	device := newAmnezia31TestDevice()
	if err := device.IpcSetOperation(strings.NewReader("random_trailers=1\ndisable_cookies=true\n\n")); err != nil {
		t.Fatal(err)
	}
	if !device.randomTrailers.Load() || !device.disableCookies.Load() {
		t.Fatal("AWG 3.1 flags were not applied")
	}

	var output bytes.Buffer
	if err := device.IpcGetOperation(&output); err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(output.String(), "random_trailers=1\n") || !strings.Contains(output.String(), "disable_cookies=1\n") {
		t.Fatalf("AWG 3.1 flags missing from UAPI output: %q", output.String())
	}

	if err := device.IpcSetOperation(strings.NewReader("random_trailers=0\ndisable_cookies=false\n\n")); err != nil {
		t.Fatal(err)
	}
	if device.randomTrailers.Load() || device.disableCookies.Load() {
		t.Fatal("AWG 3.1 flags were not reset")
	}
}

func TestAmnezia31UAPIRejectsInvalidBoolean(t *testing.T) {
	device := newAmnezia31TestDevice()
	if err := device.IpcSetOperation(strings.NewReader("random_trailers=sometimes\n\n")); err == nil {
		t.Fatal("invalid random_trailers value was accepted")
	}
	if err := device.IpcSetOperation(strings.NewReader("disable_cookies=sometimes\n\n")); err == nil {
		t.Fatal("invalid disable_cookies value was accepted")
	}
}

func TestAmnezia31HandshakeTrailerClassification(t *testing.T) {
	device := newAmnezia31TestDevice()
	packet := make([]byte, MessageInitiationSize+23)
	binary.LittleEndian.PutUint32(packet, MessageInitiationType)

	if _, messageType, _ := device.DeterminePacketTypeAndPadding(packet, make([]byte, 4)); messageType != MessageUnknownType {
		t.Fatal("trailer was accepted while random trailers were disabled")
	}

	device.randomTrailers.Store(true)
	messageSize, messageType, padding := device.DeterminePacketTypeAndPadding(packet, make([]byte, 4))
	if messageSize != MessageInitiationSize || messageType != MessageInitiationType || padding != 0 {
		t.Fatalf("unexpected classification: size=%d type=%d padding=%d", messageSize, messageType, padding)
	}
}

func TestAmnezia31HandshakeClassificationTakesPriorityOverTransport(t *testing.T) {
	device := newAmnezia31TestDevice()
	device.randomTrailers.Store(true)
	device.paddings.transport.Store(8)
	packet := make([]byte, MessageInitiationSize+23)
	binary.LittleEndian.PutUint32(packet, MessageInitiationType)
	binary.LittleEndian.PutUint32(packet[8:], MessageTransportType)

	messageSize, messageType, padding := device.DeterminePacketTypeAndPadding(packet, make([]byte, 4))
	if messageSize != MessageInitiationSize || messageType != MessageInitiationType || padding != 0 {
		t.Fatalf("handshake lost classification priority: size=%d type=%d padding=%d", messageSize, messageType, padding)
	}
}

func TestAmnezia31TrailerUsesPeerWindow(t *testing.T) {
	device := newAmnezia31TestDevice()
	device.randomTrailers.Store(true)
	peer := &Peer{device: device}
	peer.udpWindow.Store(DefaultUdpWindow)

	if got := peer.randomTrailer(DefaultUdpWindow + 1); got != 0 {
		t.Fatalf("trailer beyond UDP window = %d, want 0", got)
	}
	if got := device.randomTrailer(DefaultUdpWindow + 1); got != 0 {
		t.Fatalf("device trailer beyond UDP window = %d, want 0", got)
	}
}
