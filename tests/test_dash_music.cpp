// SPDX-License-Identifier: Apache-2.0
#include "../audio/policy/MusicActivity.h"

#include <cassert>

int main() {
    android::dash::MusicActivity music;
    assert(!music.stop(11, 10));
    assert(music.start(11, 10));
    assert(!music.start(11, 10));  // A duplicate must not leak a reference.
    assert(!music.start(11, 22));
    assert(music.start(12, 31));
    assert(!music.stop(11, 99));
    assert(!music.stop(11, 10));
    assert(!music.stop(11, 10));
    assert(music.stop(11, 22));
    assert(!music.close(11));
    assert(music.close(12));
    assert(!music.stop(12, 31));
    assert(!music.close(12));
    assert(music.start(12, 51));  // A recycled handle has a clean state.
    assert(!music.start(12, 52));
    assert(music.close(12));
    assert(music.start(12, 51));
    assert(music.stop(12, 51));
}
