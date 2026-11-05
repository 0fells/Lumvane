package boxdns

import (
	"errors"
	"fmt"
	"sync"

	"github.com/sagernet/sing/common/control"
)

type systemDNSState struct {
	mu       sync.Mutex
	enabled  bool
	modified map[int]control.Interface
}

func (s *systemDNSState) reconcile(ifc *control.Interface, requested *bool, install, restore func(control.Interface) error) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.modified == nil {
		s.modified = make(map[int]control.Interface)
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
	} else {
		s.enabled = false
		if ifc != nil {
			s.modified[ifc.Index] = *ifc
		}
	}
	var failures []error
	for index, previous := range s.modified {
		if enabled && ifc != nil && index == ifc.Index {
			continue
		}
		if err := restore(previous); err != nil {
			failures = append(failures, fmt.Errorf("restore DNS on %s: %w", previous.Name, err))
			continue
		}
		delete(s.modified, index)
	}
	if len(failures) > 0 && requested != nil && enabled && !previouslyEnabled {
		s.enabled = false
		if err := restore(*ifc); err != nil {
			failures = append(failures, fmt.Errorf("roll back DNS on %s: %w", ifc.Name, err))
		} else {
			delete(s.modified, ifc.Index)
		}
	}
	return errors.Join(failures...)
}
