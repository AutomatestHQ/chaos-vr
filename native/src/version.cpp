// SPDX-License-Identifier: MIT
#include "chaosvr/version.h"

namespace chaosvr {

const char* engine_version() { return kEngineVersion; }

int engine_api_level() { return kEngineApiLevel; }

}  // namespace chaosvr
