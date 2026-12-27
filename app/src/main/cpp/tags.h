#pragma once
#include <cstdint>
#include <vector>

// Tags are carried over byte for byte, minus ReplayGain / MP3Gain values:
// those describe the old volume and would make players correct it twice.
struct Tags {
    std::vector<uint8_t> head;  // ID3v2
    std::vector<uint8_t> tail;  // APEv2 + ID3v1
};
Tags read_tags(const uint8_t *d, size_t n);
