package protocol

// Profile-picture directory wire format, vendored from upstream
// thefeed (MIT, see ../../LICENSE-thefeed) internal/protocol/
// profile_pics.go at the pinned commit; re-implemented here in the
// same layout. The directory is served on ProfilePicsChannel
// (0xFFF7) behind the usual uint16 block-count prefix. After that
// prefix:
//
//	bundleSize  uint32   — size of the concatenated avatar bundle
//	bundleCRC   uint32   — CRC32-IEEE of the whole bundle
//	relayCount  uint8    — N
//	relays      [N]uint8 — availability bool per relay index
//	count       uint16   — number of entries
//	entries[]:
//	    usernameLen uint8
//	    username    [usernameLen]byte
//	    offset      uint32 — avatar offset inside the bundle
//	    size        uint32 — avatar size in bytes
//	    crc         uint32 — CRC32-IEEE of the avatar bytes
//	    mime        uint8  — 0=jpeg, 1=png, 2=webp
//	    dnsChannel  uint16 — per-avatar DNS media channel (0 = none)
//	    dnsBlocks   uint16 — blocks on that channel
//
// Avatar bytes are reachable two ways: sliced out of the relay bundle
// at [offset:offset+size], or fetched per entry over DNS from
// dnsChannel/dnsBlocks via the regular media path. Both verify the
// same size + CRC. ArminNg uses the per-entry DNS path.

import (
	"encoding/binary"
	"fmt"
	"hash/crc32"
)

// MIME tags carried by directory entries.
const (
	ProfilePicMimeJPEG uint8 = 0
	ProfilePicMimePNG  uint8 = 1
	ProfilePicMimeWebP uint8 = 2
)

const (
	profilePicEntryFixed   = 4 + 4 + 4 + 1 + 2 + 2 // offset+size+crc+mime+dnsCh+dnsBlk
	profilePicsHeaderFixed = 4 + 4 + 1             // bundleSize+bundleCRC+relayCount
)

// ProfilePicEntry points at one channel avatar (see layout above).
type ProfilePicEntry struct {
	Username   string
	Offset     uint32
	Size       uint32
	CRC        uint32
	MIME       uint8
	DNSChannel uint16
	DNSBlocks  uint16
}

// ProfilePicsDirectory is the decoded directory: bundle header plus
// the per-username entries.
type ProfilePicsDirectory struct {
	BundleSize uint32
	BundleCRC  uint32
	Relays     []bool
	Entries    []ProfilePicEntry
}

// HasRelay reports whether relay idx is marked available.
func (d ProfilePicsDirectory) HasRelay(idx int) bool {
	return idx >= 0 && idx < len(d.Relays) && d.Relays[idx]
}

// EncodeProfilePicsDirectory serialises the directory (used by tests;
// the server side lives upstream).
func EncodeProfilePicsDirectory(d ProfilePicsDirectory) []byte {
	relayCount := len(d.Relays)
	if relayCount > 255 {
		relayCount = 255
	}
	size := profilePicsHeaderFixed + relayCount + 2
	for _, e := range d.Entries {
		size += 1 + len(truncateUTF8(e.Username, 255)) + profilePicEntryFixed
	}
	buf := make([]byte, size)
	off := 0
	binary.BigEndian.PutUint32(buf[off:], d.BundleSize)
	off += 4
	binary.BigEndian.PutUint32(buf[off:], d.BundleCRC)
	off += 4
	buf[off] = byte(relayCount)
	off++
	for i := 0; i < relayCount; i++ {
		if d.Relays[i] {
			buf[off] = 1
		}
		off++
	}
	binary.BigEndian.PutUint16(buf[off:], uint16(len(d.Entries)))
	off += 2
	for _, e := range d.Entries {
		name := truncateUTF8(e.Username, 255)
		buf[off] = byte(len(name))
		off++
		copy(buf[off:], name)
		off += len(name)
		binary.BigEndian.PutUint32(buf[off:], e.Offset)
		off += 4
		binary.BigEndian.PutUint32(buf[off:], e.Size)
		off += 4
		binary.BigEndian.PutUint32(buf[off:], e.CRC)
		off += 4
		buf[off] = e.MIME
		off++
		binary.BigEndian.PutUint16(buf[off:], e.DNSChannel)
		off += 2
		binary.BigEndian.PutUint16(buf[off:], e.DNSBlocks)
		off += 2
	}
	return buf
}

// DecodeProfilePicsDirectory parses directory bytes (after the
// block-count prefix). Truncated input is an error, never a panic:
// these bytes come from whoever answered the DNS query.
func DecodeProfilePicsDirectory(data []byte) (ProfilePicsDirectory, error) {
	var out ProfilePicsDirectory
	if len(data) < profilePicsHeaderFixed+2 {
		return out, fmt.Errorf("profile-pics directory too short: %d bytes", len(data))
	}
	off := 0
	out.BundleSize = binary.BigEndian.Uint32(data[off:])
	off += 4
	out.BundleCRC = binary.BigEndian.Uint32(data[off:])
	off += 4
	relayCount := int(data[off])
	off++
	if off+relayCount+2 > len(data) {
		return out, fmt.Errorf("profile-pics directory: truncated relay list")
	}
	if relayCount > 0 {
		out.Relays = make([]bool, relayCount)
		for i := 0; i < relayCount; i++ {
			out.Relays[i] = data[off] != 0
			off++
		}
	}
	count := int(binary.BigEndian.Uint16(data[off:]))
	off += 2
	out.Entries = make([]ProfilePicEntry, 0, count)
	for i := 0; i < count; i++ {
		if off >= len(data) {
			return out, fmt.Errorf("profile-pics: truncated at entry %d", i)
		}
		nameLen := int(data[off])
		off++
		if off+nameLen+profilePicEntryFixed > len(data) {
			return out, fmt.Errorf("profile-pics: truncated entry %d body", i)
		}
		name := string(data[off : off+nameLen])
		off += nameLen
		entry := ProfilePicEntry{Username: name}
		entry.Offset = binary.BigEndian.Uint32(data[off:])
		off += 4
		entry.Size = binary.BigEndian.Uint32(data[off:])
		off += 4
		entry.CRC = binary.BigEndian.Uint32(data[off:])
		off += 4
		entry.MIME = data[off]
		off++
		entry.DNSChannel = binary.BigEndian.Uint16(data[off:])
		off += 2
		entry.DNSBlocks = binary.BigEndian.Uint16(data[off:])
		off += 2
		out.Entries = append(out.Entries, entry)
	}
	return out, nil
}

// VerifyProfilePicEntry returns bundle[offset:offset+size] when the
// slice is in range and its CRC32-IEEE matches the entry — the check
// that stops a misaligned bundle serving the wrong avatar.
func VerifyProfilePicEntry(bundle []byte, entry ProfilePicEntry) ([]byte, error) {
	end := uint64(entry.Offset) + uint64(entry.Size)
	if end > uint64(len(bundle)) {
		return nil, fmt.Errorf("entry %q out of range: offset=%d size=%d bundle=%d",
			entry.Username, entry.Offset, entry.Size, len(bundle))
	}
	slice := bundle[entry.Offset:end]
	if got := crc32.ChecksumIEEE(slice); got != entry.CRC {
		return nil, fmt.Errorf("entry %q crc mismatch: have %08x want %08x",
			entry.Username, got, entry.CRC)
	}
	return slice, nil
}
