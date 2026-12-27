// SPDX-License-Identifier: MIT
#include <cstring>
#include "chaosvr/version.h"
#include "cvr_test.h"

int main() {
    CVR_CHECK(std::strcmp(chaosvr::engine_version(), "1.0.0") == 0);
    CVR_CHECK(chaosvr::engine_api_level() == 1);
    return cvr_test::summary("foundation");
}
