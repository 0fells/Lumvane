package boxdns

import (
	"errors"
	"testing"

	"github.com/sagernet/sing/common/control"
)

func TestDNSRepeatedInterfaceChangesRestoreEveryAdapter(t *testing.T) {
	var state systemDNSState
	a := &control.Interface{Index: 1, Name: "ethernet"}
	b := &control.Interface{Index: 2, Name: "wifi"}
	active := map[int]bool{}
	install := func(i control.Interface) error { active[i.Index] = true; return nil }
	restore := func(i control.Interface) error { delete(active, i.Index); return nil }
	on, off := true, false
	for _, step := range []struct {
		target  *control.Interface
		desired *bool
	}{{a, &on}, {b, nil}, {a, nil}, {nil, &off}} {
		if err := state.reconcile(step.target, step.desired, install, restore); err != nil {
			t.Fatal(err)
		}
	}
	if len(active) != 0 {
		t.Fatalf("DNS left behind: %v", active)
	}
}

func TestDNSInstallFailureDoesNotEnableOrForgetPreviousAdapter(t *testing.T) {
	var state systemDNSState
	on := true
	a := &control.Interface{Index: 1, Name: "ethernet"}
	b := &control.Interface{Index: 2, Name: "wifi"}
	failure := errors.New("access denied")
	install := func(i control.Interface) error {
		if i.Index == 2 {
			return failure
		}
		return nil
	}
	restored := 0
	restore := func(control.Interface) error { restored++; return nil }
	if err := state.reconcile(b, &on, install, restore); !errors.Is(err, failure) {
		t.Fatal(err)
	}
	if state.enabled || len(state.modified) != 0 {
		t.Fatal("failed install reported as enabled")
	}
	if err := state.reconcile(a, &on, install, restore); err != nil {
		t.Fatal(err)
	}
	if err := state.reconcile(b, nil, install, restore); !errors.Is(err, failure) {
		t.Fatal(err)
	}
	if restored != 0 || len(state.modified) != 1 {
		t.Fatal("previous adapter lost after failed switch")
	}
}

func TestDNSRestoreFailureIsReturnedAndRetriedOffline(t *testing.T) {
	var state systemDNSState
	on, off := true, false
	a := &control.Interface{Index: 1, Name: "ethernet"}
	failure := errors.New("adapter unavailable")
	install := func(control.Interface) error { return nil }
	restore := func(control.Interface) error { return failure }
	if err := state.reconcile(a, &on, install, restore); err != nil {
		t.Fatal(err)
	}
	if err := state.reconcile(nil, &off, install, restore); !errors.Is(err, failure) {
		t.Fatal(err)
	}
	if state.enabled || len(state.modified) != 1 {
		t.Fatal("failed restore must remain pending")
	}
	if err := state.reconcile(nil, nil, install, func(control.Interface) error { return nil }); err != nil {
		t.Fatal(err)
	}
	if len(state.modified) != 0 {
		t.Fatal("pending restore was not retried")
	}
}

func TestDNSDisabledMonitorRecoversPreviousProcessMarker(t *testing.T) {
	var state systemDNSState
	a := &control.Interface{Index: 1, Name: "ethernet"}
	restored := false
	if err := state.reconcile(a, nil, func(control.Interface) error { t.Fatal("unexpected install"); return nil }, func(control.Interface) error { restored = true; return nil }); err != nil {
		t.Fatal(err)
	}
	if !restored {
		t.Fatal("stale DNS marker was not recovered")
	}
}

func TestDNSFailedEnableCleanupRollsBackNewAdapter(t *testing.T) {
	var state systemDNSState
	a := control.Interface{Index: 1, Name: "ethernet"}
	b := &control.Interface{Index: 2, Name: "wifi"}
	state.modified = map[int]control.Interface{1: a}
	on := true
	failure := errors.New("old adapter unavailable")
	restore := func(i control.Interface) error {
		if i.Index == 1 {
			return failure
		}
		return nil
	}
	if err := state.reconcile(b, &on, func(control.Interface) error { return nil }, restore); !errors.Is(err, failure) {
		t.Fatal(err)
	}
	if state.enabled || len(state.modified) != 1 {
		t.Fatal("failed enable left DNS enabled on the new adapter")
	}
}
