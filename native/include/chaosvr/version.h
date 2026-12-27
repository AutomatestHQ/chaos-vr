// SPDX-License-Identifier: MIT
#pragma once

namespace chaosvr {

inline constexpr const char* kEngineVersion = "1.0.0";
inline constexpr int kEngineApiLevel = 1;

const char* engine_version();
int engine_api_level();

}  // namespace chaosvr
