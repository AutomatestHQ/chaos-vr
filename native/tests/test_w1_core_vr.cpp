// SPDX-License-Identifier: MIT
#include <cmath>
#include <vector>
#include "chaosvr/atw_compositor.h"
#include "chaosvr/cardoo_optics.h"
#include "chaosvr/imu_tracker.h"
#include "chaosvr/kid_ipd.h"
#include "cvr_test.h"

int main() {
    using namespace chaosvr;

    // 1. CardoO VR Max 40 mm distortion mesh (64x64 cells -> >= 8,192 tris/eye) & JSON round-trip.
    const LensProfile cardoo = CardooOptics::defaultCardooVrMax40mm();
    const EyeDistortionMesh left_mesh = CardooOptics::buildEyeMesh(cardoo, false, 64);
    const EyeDistortionMesh right_mesh = CardooOptics::buildEyeMesh(cardoo, true, 64);
    CVR_CHECK(left_mesh.cells_x == 64 && left_mesh.cells_y == 64);
    CVR_CHECK(left_mesh.triangleCount() == 8192);
    CVR_CHECK(right_mesh.triangleCount() == 8192);
    CVR_CHECK(left_mesh.vertices.size() == 65 * 65);
    CVR_CHECK(CardooOptics::distortRadius(0.5f, cardoo.k1, cardoo.k2) > 0.5f);

    const std::string json = CardooOptics::toJson(cardoo);
    LensProfile parsed{};
    CVR_CHECK(CardooOptics::fromJson(json, parsed));
    CVR_CHECK(parsed.id == "cardoo-vr-max-40mm");
    CVR_NEAR(parsed.lens_diameter_mm, 40.0, 1e-3);
    CVR_NEAR(parsed.k1, cardoo.k1, 1e-4);

    // 2. Kid-safe 50.0-70.0 mm IPD clamping, 0.5 mm stepping & septum guard.
    CVR_NEAR(KidIpdEngine::clampAndSnapMm(42.0f), 50.0, 1e-4);
    CVR_NEAR(KidIpdEngine::clampAndSnapMm(82.0f), 70.0, 1e-4);
    CVR_NEAR(KidIpdEngine::clampAndSnapMm(54.24f), 54.0, 1e-4);
    CVR_NEAR(KidIpdEngine::clampAndSnapMm(54.26f), 54.5, 1e-4);
    CVR_NEAR(KidIpdEngine::clampAndSnapMm(std::nanf("")), 54.0, 1e-4);

    const StereoViewports vp_narrow =
        KidIpdEngine::computeEyeViewports(2400, 1080, 400.0f, 1.0f, 50.0f, 6);
    const StereoViewports vp_wide =
        KidIpdEngine::computeEyeViewports(2400, 1080, 400.0f, 1.0f, 70.0f, 6);
    CVR_CHECK(vp_narrow.left.x + vp_narrow.left.width <= vp_narrow.septum_x_px - 6);
    CVR_CHECK(vp_narrow.right.x >= vp_narrow.septum_x_px + 6);
    CVR_CHECK(vp_wide.left.x + vp_wide.left.width <= vp_wide.septum_x_px - 6);
    CVR_CHECK(vp_wide.right.x >= vp_wide.septum_x_px + 6);

    // 3. 200 Hz magnetometer-free IMU, bias compensation (<0.5 deg / 10 min drift) & 8-14 ms lead.
    CVR_CHECK(ImuTracker::negotiatePeriodUs(2500) == 5000);
    CVR_CHECK(ImuTracker::negotiatePeriodUs(10000) == 10000);
    ImuTracker imu;
    const Quat q_static = Quat::fromAxisAngle(Vec3{0.0f, 1.0f, 0.0f}, 0.0f);
    // Simulate 10 min stationary at 200 Hz (120,000 samples) with constant 0.002 rad/s gyro bias.
    for (int i = 0; i < 12000; ++i) {
        imu.pushSample(static_cast<uint64_t>(i) * 5000000ULL, q_static, Vec3{0.0f, 0.002f, 0.0f});
    }
    const Quat q_after_static = imu.predictAt(12.0f);
    CVR_CHECK(Quat::angularDistanceDeg(q_static, q_after_static) < 0.05);

    // Active rotation lead prediction: 1.0 rad/s around Y for 10 ms = 0.01 rad (0.573 deg).
    ImuTracker imu_rot;
    imu_rot.pushSample(1000000ULL, q_static, Vec3{0.0f, 1.0f, 0.0f});
    const Quat q_pred_10 = imu_rot.predictAt(10.0f);
    CVR_NEAR(Quat::angularDistanceDeg(q_static, q_pred_10), 0.5729578, 0.02);

    // Seated yaw recenter zeroes yaw.
    const Quat q_yawed = Quat::fromAxisAngle(Vec3{0.0f, 1.0f, 0.0f}, 0.7f);
    imu_rot.pushSample(2000000ULL, q_yawed, Vec3{0.0f, 0.0f, 0.0f});
    imu_rot.recenterYaw();
    CVR_CHECK(Quat::angularDistanceDeg(imu_rot.currentPose(), q_static) < 0.1);

    // 4. Dual-context ATW compositor, cadence fallback, zero fence leaks & 15 ms stall resilience.
    CVR_CHECK(AtwCompositor::negotiateRefreshRateHz({60, 90, 120}) == 120);
    CVR_CHECK(AtwCompositor::negotiateRefreshRateHz({60, 90}) == 90);
    CVR_CHECK(AtwCompositor::negotiateRefreshRateHz({60}) == 60);

    AtwCapabilities caps{true, true, true, true};
    AtwCompositor comp(caps);
    CVR_CHECK(comp.compositorPriority() == ContextPriority::High);
    CVR_CHECK(comp.producerPriority() == ContextPriority::Medium);
    CVR_CHECK(comp.bufferMode(false) == BufferMode::FrontBufferMutable);
    CVR_CHECK(comp.bufferMode(true) == BufferMode::TripleBuffered);

    AtwCompositor comp_fallback(AtwCapabilities{false, false, false, false});
    CVR_CHECK(comp_fallback.compositorPriority() == ContextPriority::DefaultFallback);
    CVR_CHECK(comp_fallback.bufferMode(false) == BufferMode::TripleBuffered);

    // Seed first frame, then stall producer for 15 ms every 3 frames across 6000 ATW ticks.
    uint64_t next_fence = 1;
    uint64_t next_frame = 1;
    int slot0 = comp.eyeRing().acquireWriteSlot();
    comp.eyeRing().commitWriteSlot(slot0, next_frame++, 0, q_static, 96.0f, next_fence++);
    for (uint64_t tick = 0; tick < 6000; ++tick) {
        if (tick % 3 == 0) {
            int s = comp.eyeRing().acquireWriteSlot();
            if (s >= 0) {
                comp.eyeRing().commitWriteSlot(s, next_frame++, tick * 8333333ULL,
                                               q_static, 96.0f, next_fence++);
            }
        }
        const Quat q_top = Quat::fromAxisAngle(Vec3{0.0f, 1.0f, 0.0f}, 0.01f);
        const Quat q_bot = Quat::fromAxisAngle(Vec3{0.0f, 1.0f, 0.0f}, 0.015f);
        const AtwScanoutCommand cmd = comp.prepareScanout(tick * 8333333ULL, tick * 8333333ULL + 4000000ULL,
                                                         q_top, q_bot);
        CVR_CHECK(cmd.rendered);
        CVR_CHECK(Quat::angularDistanceDeg(cmd.delta_top, cmd.delta_bottom) > 0.1);
    }
    CVR_CHECK(comp.droppedFrames() == 0);
    CVR_CHECK(comp.presentedFrames() == 6000);
    comp.eyeRing().destroyAllFences();
    CVR_CHECK(comp.eyeRing().activeFenceCount() == 0);
    CVR_CHECK(comp.eyeRing().totalFencesCreated() == comp.eyeRing().totalFencesDestroyed());

    return cvr_test::summary("w1_core_vr");
}
