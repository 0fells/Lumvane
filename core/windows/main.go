package main

import (
	"LumvaneCore/internal/boxdns"
	"LumvaneCore/internal/boxmain"
	"LumvaneCore/ipc"
	"LumvaneCore/parentcheck"
	"fmt"
	"github.com/xtls/xray-core/core"
	"log"
	"net"
	"os"
	"runtime"
	runtimeDebug "runtime/debug"
	"runtime/metrics"
	"runtime/pprof"
	"syscall"
	"time"

	_ "LumvaneCore/internal/distro/all"
	C "github.com/sagernet/sing-box/constant"
)

const (
	memoryLimit           = 2 * 1024 * 1024 * 1024
	memoryPanicThreshold  = 1536 * 1024 * 1024
	memoryCheckInterval   = 2 * time.Second
	memoryForcedGCBackoff = 30 * time.Second
)

func liveHeap() uint64 {
	sample := []metrics.Sample{{Name: "/gc/heap/live:bytes"}}
	metrics.Read(sample)
	return sample[0].Value.Uint64()
}

func watchMemory() {
	for {
		time.Sleep(memoryCheckInterval)

		if liveHeap() < memoryPanicThreshold {
			continue
		}

		runtimeDebug.FreeOSMemory()
		live := liveHeap()
		if live < memoryPanicThreshold {
			time.Sleep(memoryForcedGCBackoff)
			continue
		}

		log.Printf("memory watchdog: %d MiB live after a forced GC, %d goroutines",
			live>>20, runtime.NumGoroutine())
		if path, err := writeHeapProfile(); err != nil {
			log.Printf("memory watchdog: could not write heap profile: %v", err)
		} else {
			log.Printf("memory watchdog: heap profile written to %s", path)
		}
		panic(fmt.Sprintf("Live heap reached %d MiB after a forced GC, this is not normal", live>>20))
	}
}

func writeHeapProfile() (string, error) {
	f, err := os.CreateTemp("", "lumvane-core-heap-*.pprof")
	if err != nil {
		return "", err
	}
	defer f.Close()
	if err = pprof.WriteHeapProfile(f); err != nil {
		return "", err
	}
	return f.Name(), f.Sync()
}

func RunCore() {
	socketName := os.Getenv("LUMVANE_CORE_SOCKET")
	if socketName == "" {
		log.Fatal("LUMVANE_CORE_SOCKET not set")
	}
	debug = os.Getenv("LUMVANE_CORE_DEBUG") == "1"

	parentcheck.CheckParentProcess()

	boxmain.DisableColor()

	var conn net.Conn
	var err error
	for i := 0; i < 10; i++ {
		conn, err = ipc.ConnectIPC(socketName, parentcheck.ParentPID)
		if err == nil {
			break
		}
		log.Printf("IPC connect attempt %d/10 failed: %v", i+1, err)
		time.Sleep(500 * time.Millisecond)
	}
	if err != nil {
		log.Fatalf("failed to connect to GUI socket after 10 attempts: %v", err)
	}

	if err := boxdns.Start(); err != nil {
		log.Fatalf("initialize interface monitor: %v", err)
	}
	watchXrayEgressInterface()
	defer func() {
		if err := boxdns.Shutdown(); err != nil {
			log.Printf("restore system DNS at shutdown: %v", err)
		}
	}()
	go watchParent(conn)
	fmt.Println("Core Has Successfully Connected to Lumvane!")
	runDispatch(conn)
	log.Println("IPC connection dropped, exiting")
}

func watchParent(conn net.Conn) {
	defer conn.Close()
	parent, err := os.FindProcess(parentcheck.ParentPID)
	if err != nil {
		log.Println("find parent:", err)
		return
	}
	if runtime.GOOS == "windows" {
		state, err := parent.Wait()
		log.Println("parent exited:", state, err)
		return
	}
	for {
		time.Sleep(10 * time.Second)
		if err := parent.Signal(syscall.Signal(0)); err != nil {
			log.Println("parent exited:", err)
			return
		}
	}
}

func main() {
	defer func() {
		if err := recover(); err != nil {
			fmt.Fprintf(os.Stderr, "Core panicked: %v\n%s\n", err, runtimeDebug.Stack())
			os.Exit(2)
		}
	}()
	fmt.Println("sing-box:", C.Version)
	fmt.Println("Xray-core:", core.Version())
	fmt.Println()
	runtimeDebug.SetMemoryLimit(memoryLimit)
	go watchMemory()

	RunCore()
	os.Exit(1)
}
