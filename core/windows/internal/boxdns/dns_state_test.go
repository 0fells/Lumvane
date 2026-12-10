package boxdns

import (
	"errors"
	"testing"

	"github.com/sagernet/sing/common/control"
)

func testDNSState(stale ...control.Interface) *systemDNSState {
	return &systemDNSState{
		acquire:  func() (func(), error) { return func() {}, nil },
		discover: func() ([]control.Interface, error) { return stale, nil },
	}
}

func TestDNSRepeatedInterfaceChangesRestoreEveryAdapter(t *testing.T) {
	state := testDNSState()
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
	state := testDNSState()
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
	state := testDNSState()
	on, off := true, false
	a := &control.Interface{Index: 1, Name: "ethernet"}
	failure := errors.New("adapter unavailable")
	install := func(control.Interface) error { return nil }
	restore := func(control.Interface) error { return failure }
	if err := state.reconcile(a, &on, install, restore); err != nil {
		t.Fatal(err)
	}
	if err := state.reconcile(a, &off, install, restore); !errors.Is(err, failure) {
		t.Fatal(err)
	}
	if !state.enabled || len(state.applied) != 1 {
		t.Fatal("the current adapter still needs the running DNS listener")
	}
	if state.release == nil {
		t.Fatal("released system DNS while restoration was still pending")
	}
	b := &control.Interface{Index: 2, Name: "wifi"}
	if err := state.clearOwned(b, restore); err != nil || state.enabled || len(state.modified) != 1 {
		t.Fatalf("an inactive adapter must not block profile stop: %v", err)
	}
	if err := state.reconcile(nil, nil, install, func(control.Interface) error { return nil }); err != nil {
		t.Fatal(err)
	}
	if len(state.modified) != 0 || state.release != nil {
		t.Fatal("pending restore was not retried")
	}
}

func TestDNSFailedInstallRollbackKeepsTheListenerUntilRestore(t *testing.T) {
	old := control.Interface{Index: 1, Name: "old"}
	current := &control.Interface{Index: 2, Name: "current"}
	state := testDNSState(old)
	on := true
	failure := errors.New("restore failed")
	install := func(control.Interface) error { return nil }
	restore := func(control.Interface) error { return failure }
	if err := state.reconcile(current, &on, install, restore); !errors.Is(err, failure) || state.enabled {
		t.Fatalf("failed install should leave recovery pending: %v", err)
	}
	if err := state.clearOwned(current, restore); !errors.Is(err, failure) {
		t.Fatalf("cannot stop the listener while current DNS still points to it: %v", err)
	}
}

func TestDNSDisabledMonitorRecoversPreviousProcessMarker(t *testing.T) {
	a := &control.Interface{Index: 1, Name: "ethernet"}
	state := testDNSState(*a)
	restored := false
	if err := state.reconcile(a, nil, func(control.Interface) error { t.Fatal("unexpected install"); return nil }, func(control.Interface) error { restored = true; return nil }); err != nil {
		t.Fatal(err)
	}
	if !restored {
		t.Fatal("stale DNS marker was not recovered")
	}
}

func TestDNSFailedEnableCleanupRollsBackNewAdapter(t *testing.T) {
	a := control.Interface{Index: 1, Name: "ethernet"}
	b := &control.Interface{Index: 2, Name: "wifi"}
	state := testDNSState(a)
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

func TestDNSOtherInstanceCannotChangeOwnerAndRecoversAfterItExits(t *testing.T) {
	active := make(map[int]control.Interface)
	var held bool
	acquire := func() (func(), error) {
		if held {
			return nil, errDNSInUse
		}
		held = true
		return func() { held = false }, nil
	}
	discover := func() ([]control.Interface, error) {
		var found []control.Interface
		for _, candidate := range active {
			found = append(found, candidate)
		}
		return found, nil
	}
	install := func(i control.Interface) error { active[i.Index] = i; return nil }
	restore := func(i control.Interface) error { delete(active, i.Index); return nil }
	a := control.Interface{Index: 1, Name: "ethernet"}
	b := control.Interface{Index: 2, Name: "wifi"}
	on, off := true, false
	owner := &systemDNSState{acquire: acquire, discover: discover}
	other := &systemDNSState{acquire: acquire, discover: discover}
	if err := owner.reconcile(&a, &on, install, restore); err != nil {
		t.Fatal(err)
	}

	active[b.Index] = b
	if err := other.reconcile(&a, nil, install, restore); err != nil {
		t.Fatal(err)
	}
	for _, desired := range []*bool{&on, &off} {
		if err := other.reconcile(&a, desired, install, restore); !errors.Is(err, errDNSInUse) {
			t.Fatalf("expected owner conflict, got %v", err)
		}
	}
	if len(active) != 2 || !held {
		t.Fatal("a second instance touched the owner's DNS")
	}
	owner.release()
	if err := other.reconcile(nil, nil, install, restore); err != nil {
		t.Fatal(err)
	}
	if len(active) != 0 || held {
		t.Fatal("abandoned adapters were not restored")
	}
}

func TestDNSShutdownRestoresBeforeReleasingOwnership(t *testing.T) {
	state := testDNSState()
	leased := false
	state.acquire = func() (func(), error) {
		leased = true
		return func() { leased = false }, nil
	}
	a := control.Interface{Index: 1, Name: "ethernet"}
	on := true
	install := func(control.Interface) error { return nil }
	mustRestore := true
	restore := func(i control.Interface) error {
		if !leased || i.Index != a.Index {
			t.Fatalf("invalid restore without ownership: %+v", i)
		}
		mustRestore = false
		return nil
	}
	if err := state.reconcile(&a, &on, install, restore); err != nil {
		t.Fatal(err)
	}
	if err := state.shutdown(restore); err != nil || mustRestore || leased {
		t.Fatalf("shutdown left DNS behind: %v", err)
	}
	if err := state.reconcile(&a, &on, install, restore); err == nil {
		t.Fatal("accepted a DNS request after shutdown")
	}
}
