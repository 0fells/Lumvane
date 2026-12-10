package boxdns

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"
)

func TestDNSOwnershipReleasesAfterProcessTerminates(t *testing.T) {
	const childLease = "LUMVANE_TEST_DNS_FILE"
	if name := os.Getenv(childLease); name != "" {
		release, err := acquireDNSFile(name, nil)
		if err != nil {
			t.Fatal(err)
		}
		defer release()
		fmt.Println("ready")
		time.Sleep(time.Minute)
		return
	}

	name := filepath.Join(t.TempDir(), "system-dns.lock")
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, os.Args[0], "-test.run=^TestDNSOwnershipReleasesAfterProcessTerminates$")
	cmd.Env = append(os.Environ(), childLease+"="+name)
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		t.Fatal(err)
	}
	if err = cmd.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		_ = cmd.Process.Kill()
		_ = cmd.Wait()
	})
	if line, err := bufio.NewReader(stdout).ReadString('\n'); err != nil || line != "ready\n" {
		t.Fatalf("child did not acquire the DNS lease: %q, %v", line, err)
	}
	if release, err := acquireDNSFile(name, nil); !errors.Is(err, errDNSInUse) {
		if release != nil {
			release()
		}
		t.Fatalf("expected owner conflict, got %v", err)
	}
	if err := cmd.Process.Kill(); err != nil {
		t.Fatal(err)
	}
	_ = cmd.Wait()

	release, err := acquireDNSFile(name, nil)
	if err != nil {
		t.Fatalf("acquire after process termination: %v", err)
	}
	defer release()
}

func TestDNSOwnershipKeepsExistingUnexpectedFile(t *testing.T) {
	path := filepath.Join(t.TempDir(), "system-dns.lock")
	if err := os.WriteFile(path, []byte("fixture"), 0600); err != nil {
		t.Fatal(err)
	}
	if release, err := acquireDNSFile(path, nil); err == nil {
		release()
		t.Fatal("an existing nonempty file was accepted as the lock")
	}
	if content, err := os.ReadFile(path); err != nil || string(content) != "fixture" {
		t.Fatalf("the existing file was changed: %q, %v", content, err)
	}
}
