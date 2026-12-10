package boxdns

import (
	"errors"
	"fmt"
	"path/filepath"
	"unsafe"

	"golang.org/x/sys/windows"
)

func acquireSystemDNSOwnership() (func(), error) {
	dir, err := windows.KnownFolderPath(windows.FOLDERID_ProgramFiles, windows.KF_FLAG_DEFAULT_PATH)
	if err != nil {
		return nil, fmt.Errorf("locate protected system DNS lock directory: %w", err)
	}
	descriptor, err := windows.SecurityDescriptorFromString("D:P(A;;GA;;;SY)(A;;GA;;;BA)")
	if err != nil {
		return nil, fmt.Errorf("create system DNS ownership permissions: %w", err)
	}
	attrs := windows.SecurityAttributes{SecurityDescriptor: descriptor}
	attrs.Length = uint32(unsafe.Sizeof(attrs))
	return acquireDNSFile(filepath.Join(dir, "Lumvane.SystemDNS.lock"), &attrs)
}

func acquireDNSFile(path string, attrs *windows.SecurityAttributes) (func(), error) {
	filename, err := windows.UTF16PtrFromString(path)
	if err != nil {
		return nil, err
	}

	handle, err := windows.CreateFile(filename, windows.GENERIC_READ|windows.GENERIC_WRITE, 0, attrs, windows.OPEN_ALWAYS,
		windows.FILE_FLAG_OPEN_REPARSE_POINT, 0)
	if errors.Is(err, windows.ERROR_SHARING_VIOLATION) {
		return nil, errDNSInUse
	}
	if err != nil {
		return nil, fmt.Errorf("acquire system DNS ownership: %w", err)
	}
	var info windows.ByHandleFileInformation
	if err := windows.GetFileInformationByHandle(handle, &info); err != nil ||
		info.FileAttributes&(windows.FILE_ATTRIBUTE_REPARSE_POINT|windows.FILE_ATTRIBUTE_DIRECTORY) != 0 ||
		info.NumberOfLinks != 1 || info.FileSizeHigh != 0 || info.FileSizeLow != 0 {
		_ = windows.CloseHandle(handle)
		return nil, errors.New("System DNS lock path is not an empty regular file")
	}
	return func() { _ = windows.CloseHandle(handle) }, nil
}
