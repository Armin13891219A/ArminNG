package client

// Channel profile pictures, vendored from upstream thefeed (MIT, see
// ../../LICENSE-thefeed) internal/client/profile_pics.go at the pinned
// commit: the directory lives on ProfilePicsChannel (0xFFF7) behind a
// uint16 block-count prefix in block 0; each entry then points at its
// avatar either inside the relay bundle (offset/size) or on its own
// DNS media channel (DNSChannel/DNSBlocks, fetched via FetchMedia).
// ArminNg uses the per-entry DNS path so avatars work over every
// transport, including pure-DNS shutdown conditions.

import (
	"context"
	"encoding/binary"
	"fmt"
	"sync"
	"time"

	"arminng/feedcore/protocol"
)

// ProfilePicEntry is one avatar pointer from the directory.
type ProfilePicEntry struct {
	Username   string
	Offset     uint32
	Size       uint32
	CRC        uint32
	MIME       uint8
	DNSChannel uint16
	DNSBlocks  uint16
}

// MimeString maps the entry's MIME tag to a content type.
func (p ProfilePicEntry) MimeString() string {
	switch p.MIME {
	case protocol.ProfilePicMimePNG:
		return "image/png"
	case protocol.ProfilePicMimeWebP:
		return "image/webp"
	default:
		return "image/jpeg"
	}
}

// Extension maps the entry's MIME tag to a file extension.
func (p ProfilePicEntry) Extension() string {
	switch p.MIME {
	case protocol.ProfilePicMimePNG:
		return ".png"
	case protocol.ProfilePicMimeWebP:
		return ".webp"
	default:
		return ".jpg"
	}
}

// ProfilePicsDirectory is the client view of the directory.
type ProfilePicsDirectory struct {
	BundleSize uint32
	BundleCRC  uint32
	Relays     []bool
	Entries    []ProfilePicEntry
}

// FetchProfilePicDirectory pulls and decodes the directory. Avatar
// bytes are NOT fetched here. A server without profile pics (or an
// older one) yields an empty directory and no error.
func (f *Fetcher) FetchProfilePicDirectory(ctx context.Context) (ProfilePicsDirectory, error) {
	fetchCtx, cancel := context.WithTimeout(ctx, time.Minute)
	defer cancel()

	block0, err := f.FetchBlock(fetchCtx, protocol.ProfilePicsChannel, 0)
	if err != nil {
		return ProfilePicsDirectory{}, fmt.Errorf("fetch profile-pics: %w", err)
	}
	if len(block0) < 2 {
		return ProfilePicsDirectory{}, nil
	}
	totalBlocks := int(binary.BigEndian.Uint16(block0))
	if totalBlocks <= 1 {
		return decodeProfilePicsDirectory(block0[2:])
	}
	if totalBlocks > 512 {
		return ProfilePicsDirectory{}, fmt.Errorf("profile-pics directory claims %d blocks", totalBlocks)
	}

	blocks := make([][]byte, totalBlocks)
	blocks[0] = block0[2:]
	errs := make([]error, totalBlocks)
	var wg sync.WaitGroup
	sem := make(chan struct{}, 5)
	for blk := 1; blk < totalBlocks; blk++ {
		wg.Add(1)
		go func(blk int) {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
			blocks[blk], errs[blk] = f.FetchBlock(fetchCtx, protocol.ProfilePicsChannel, uint16(blk))
		}(blk)
	}
	wg.Wait()
	var all []byte
	for blk := range blocks {
		if errs[blk] != nil {
			return ProfilePicsDirectory{}, fmt.Errorf("fetch profile-pics block %d: %w", blk, errs[blk])
		}
		all = append(all, blocks[blk]...)
	}
	return decodeProfilePicsDirectory(all)
}

func decodeProfilePicsDirectory(data []byte) (ProfilePicsDirectory, error) {
	if len(data) == 0 {
		return ProfilePicsDirectory{}, nil
	}
	dir, err := protocol.DecodeProfilePicsDirectory(data)
	if err != nil {
		return ProfilePicsDirectory{}, fmt.Errorf("decode profile-pics: %w", err)
	}
	out := ProfilePicsDirectory{
		BundleSize: dir.BundleSize,
		BundleCRC:  dir.BundleCRC,
		Relays:     append([]bool(nil), dir.Relays...),
		Entries:    make([]ProfilePicEntry, len(dir.Entries)),
	}
	for i, e := range dir.Entries {
		out.Entries[i] = ProfilePicEntry{
			Username:   e.Username,
			Offset:     e.Offset,
			Size:       e.Size,
			CRC:        e.CRC,
			MIME:       e.MIME,
			DNSChannel: e.DNSChannel,
			DNSBlocks:  e.DNSBlocks,
		}
	}
	return out, nil
}
