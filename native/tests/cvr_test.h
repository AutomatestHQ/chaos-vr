// SPDX-License-Identifier: MIT
#pragma once

#include <cmath>
#include <cstdio>
#include <cstdlib>

namespace cvr_test {

inline int& fail_count() {
    static int c = 0;
    return c;
}

inline int& check_count() {
    static int c = 0;
    return c;
}

inline void check_true(bool cond, const char* expr, const char* file, int line) {
    ++check_count();
    if (!cond) {
        ++fail_count();
        std::fprintf(stderr, "FAIL %s:%d: %s\n", file, line, expr);
    }
}

inline void check_near(double a, double b, double eps, const char* expr, const char* file, int line) {
    ++check_count();
    if (std::fabs(a - b) > eps || std::isnan(a) || std::isnan(b)) {
        ++fail_count();
        std::fprintf(stderr, "FAIL %s:%d: %s (got %.6f, expected %.6f, eps %.6f)\n",
                     file, line, expr, a, b, eps);
    }
}

inline int summary(const char* suite) {
    if (fail_count() > 0) {
        std::fprintf(stderr, "[%s] FAILED (%d/%d checks failed)\n",
                     suite, fail_count(), check_count());
        return 1;
    }
    std::printf("[%s] PASS (%d checks)\n", suite, check_count());
    return 0;
}

}  // namespace cvr_test

#define CVR_CHECK(expr) ::cvr_test::check_true((expr), #expr, __FILE__, __LINE__)
#define CVR_NEAR(a, b, eps) ::cvr_test::check_near((a), (b), (eps), #a " ~= " #b, __FILE__, __LINE__)
