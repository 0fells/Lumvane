package boxdns

import (
	"errors"
	"fmt"
	"sync"

	"github.com/sagernet/sing/common/control"
)

var errDNSInUse = errors.New("System DNS is in use by another Lumvane instance")

type systemDNSState struct {
	mu       sync.Mutex
	acquire  func() (func(), error)
	discover func() ([]control.Interface, error)
	release  func()
	closed   bool
	enabled  bool
	modified map[int]control.Interface
	applied  map[int]bool
}

func (s *systemDNSState) reconcile(ifc *control.Interface, requested *bool, install, restore func(control.Interface) error) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.closed {
		if requested != nil {
			return errors.New("System DNS manager is closing")
		}
		return nil
	}

	if requested == nil && ifc == nil && s.enabled {
		return nil
	}
	defer s.releaseIfIdle()
	if s.release == nil {
		release, err := s.acquire()
		if err != nil {
			if requested == nil && errors.Is(err, errDNSInUse) {
				return nil
			}
			return err
		}
		s.release = release
		stale, err := s.discover()
		if err != nil {
			return err
		}
		s.modified = make(map[int]control.Interface, len(stale))
		s.applied = make(map[int]bool)
		for _, candidate := range stale {
			s.modified[candidate.Index] = candidate
		}
	}
	previouslyEnabled := s.enabled
	enabled := s.enabled
	if requested != nil {
		enabled = *requested
	}
	if enabled {
		if ifc == nil {
			if requested != nil {
				return errors.New("Default interface is unavailable")
			}
			return nil
		}
		if err := install(*ifc); err != nil {
			return err
		}
		s.enabled = true
		s.modified[ifc.Index] = *ifc
		s.applied[ifc.Index] = true
	} else {
		s.enabled = false
	}
	var keep *control.Interface
	if enabled {
		keep = ifc
	}
	failures := s.restoreModified(keep, restore)
	if !enabled {
		if requested == nil {
			return errors.Join(failures...)
		}
		return s.finishClear(ifc, previouslyEnabled, failures)
	}
	if len(failures) > 0 && requested != nil && !previouslyEnabled {
		s.enabled = false
		if err := restore(*ifc); err != nil {
			failures = append(failures, fmt.Errorf("roll back DNS on %s: %w", ifc.Name, err))
		} else {
			delete(s.modified, ifc.Index)
			delete(s.applied, ifc.Index)
		}
	}
	return errors.Join(failures...)
}

func (s *systemDNSState) restoreModified(keep *control.Interface, restore func(control.Interface) error) []error {
	var failures []error
	for index, previous := range s.modified {
		if keep != nil && index == keep.Index {
			continue
		}
		if err := restore(previous); err != nil {
			failures = append(failures, fmt.Errorf("restore DNS on %s: %w", previous.Name, err))
			continue
		}
		delete(s.modified, index)
		delete(s.applied, index)
	}
	return failures
}

func (s *systemDNSState) releaseIfIdle() {
	if s.release != nil && !s.enabled && len(s.modified) == 0 {
		s.release()
		s.release = nil
	}
}

func (s *systemDNSState) shutdown(restore func(control.Interface) error) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.closed = true
	s.enabled = false
	err := errors.Join(s.restoreModified(nil, restore)...)
	if s.release != nil {
		s.release()
		s.release = nil
	}
	return err
}

func (s *systemDNSState) clearOwned(ifc *control.Interface, restore func(control.Interface) error) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	defer s.releaseIfIdle()
	previouslyEnabled := s.enabled
	s.enabled = false
	return s.finishClear(ifc, previouslyEnabled, s.restoreModified(nil, restore))
}

func (s *systemDNSState) finishClear(ifc *control.Interface, previouslyEnabled bool, failures []error) error {
	if ifc != nil && s.applied[ifc.Index] {
		s.enabled = previouslyEnabled
		return errors.Join(failures...)
	}
	return nil
}
