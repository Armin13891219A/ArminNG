package protocol

import (
	"hash/crc32"
	"testing"
)

func TestProfilePicsDirectoryRoundTrip(t *testing.T) {
	alice := []byte("alice-avatar-bytes")
	bob := []byte("bob!")
	bundle := append(append([]byte{}, alice...), bob...)
	dir := ProfilePicsDirectory{
		BundleSize: uint32(len(bundle)),
		BundleCRC:  crc32.ChecksumIEEE(bundle),
		Relays:     []bool{false, true},
		Entries: []ProfilePicEntry{
			{Username: "alice", Offset: 0, Size: uint32(len(alice)),
				CRC: crc32.ChecksumIEEE(alice), MIME: ProfilePicMimeJPEG,
				DNSChannel: 41001, DNSBlocks: 3},
			{Username: "bob_channel", Offset: uint32(len(alice)), Size: uint32(len(bob)),
				CRC: crc32.ChecksumIEEE(bob), MIME: ProfilePicMimePNG,
				DNSChannel: 0, DNSBlocks: 0},
		},
	}
	got, err := DecodeProfilePicsDirectory(EncodeProfilePicsDirectory(dir))
	if err != nil {
		t.Fatal(err)
	}
	if got.BundleSize != dir.BundleSize || got.BundleCRC != dir.BundleCRC {
		t.Errorf("header mismatch: %+v", got)
	}
	if len(got.Relays) != 2 || got.Relays[0] || !got.Relays[1] || !got.HasRelay(1) || got.HasRelay(5) {
		t.Errorf("relays mismatch: %v", got.Relays)
	}
	if len(got.Entries) != 2 || got.Entries[0] != dir.Entries[0] || got.Entries[1] != dir.Entries[1] {
		t.Errorf("entries mismatch: %+v", got.Entries)
	}
	slice, err := VerifyProfilePicEntry(bundle, got.Entries[0])
	if err != nil || string(slice) != string(alice) {
		t.Errorf("verify alice: %q %v", slice, err)
	}
	bad := got.Entries[0]
	bad.CRC ^= 1
	if _, err := VerifyProfilePicEntry(bundle, bad); err == nil {
		t.Error("crc mismatch not detected")
	}
	oob := got.Entries[0]
	oob.Offset = 1 << 30
	if _, err := VerifyProfilePicEntry(bundle, oob); err == nil {
		t.Error("out-of-range entry not detected")
	}
}

func TestProfilePicsDirectoryTruncated(t *testing.T) {
	full := EncodeProfilePicsDirectory(ProfilePicsDirectory{
		Relays:  []bool{true},
		Entries: []ProfilePicEntry{{Username: "alice", Size: 10, CRC: 1, DNSChannel: 5, DNSBlocks: 1}},
	})
	for cut := 0; cut < len(full); cut++ {
		if _, err := DecodeProfilePicsDirectory(full[:cut]); err == nil {
			t.Errorf("truncated at %d bytes decoded without error", cut)
		}
	}
}
