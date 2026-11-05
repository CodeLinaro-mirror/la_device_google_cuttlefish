/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.cuttlefish.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.android.tradefed.log.LogUtil.CLog;
import com.android.tradefed.testtype.DeviceJUnit4ClassRunner;
import com.android.tradefed.testtype.junit4.BaseHostJUnit4Test;
import com.android.tradefed.util.CommandResult;
import com.android.tradefed.util.CommandStatus;
import com.android.tradefed.util.FileUtil;
import com.android.tradefed.util.RunUtil;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Tests cross-validation between SurfaceFlinger ScreenCapture (RenderEngine GPU composition)
 * and VKMS DRM Writeback (DRM_MODE_CONNECTOR_WRITEBACK hardware plane scanout) on Cuttlefish.
 *
 * Validates:
 * 1. Visual parity between GPU-composited frames and VKMS hardware plane scanout.
 * 2. Hardware cursor plane atomic commits and VKMS writeback scanout integrity during cursor
 *    activity.
 */
@RunWith(DeviceJUnit4ClassRunner.class)
public class CfVkmsVsScreenCaptureTest extends BaseHostJUnit4Test {

    private static final String TMP_DIR = "/data/local/tmp/cf_writeback";
    private static final String DUMPSYS_SF = "dumpsys SurfaceFlinger";
    private static final String READBACK_FLAG = "debug.sf.productionize_readback_screenshot";
    private static final long BOOT_TIMEOUT_MS = 90 * 1000;
    private static final long CURSOR_POLL_TIMEOUT_MS = 20 * 1000;
    private static final int COLOR_TOLERANCE = 15; // Per-channel delta tolerance
    private static final double MAX_ALLOWABLE_RMSE = 10.0; // Root Mean Square Error threshold
    private static final double MAX_OUTLIER_PIXEL_RATIO = 0.005; // Max 0.5% outlier pixels

    private static final Pattern CURSOR_FRAMES_PATTERN =
            Pattern.compile("Cursor plane frames: (\\d+)");
    private static final Pattern FAILED_CURSOR_FRAMES_PATTERN =
            Pattern.compile("Failed cursor test commit frames: (\\d+)");
    // drm_hwcomposer prints a since-boot block and a since-last-dumpsys block per display; the
    // latter shrinks to "No stats yet" when idle, so only the since-boot blocks are reliable.
    private static final Pattern BOOT_STATS_PATTERN = Pattern.compile(
            "Statistics since system boot:(.*?)Statistics since last dumpsys request:",
            Pattern.DOTALL);

    /** drm_hwcomposer since-boot cursor counters summed over all displays. */
    private record CursorStats(int frames, int failed) {}

    /** Pixel parity metrics between GPU screencap and VKMS writeback frames. */
    private record ParityMetrics(
            double rmse, double outlierRatio, long outlierPixels, long totalPixels) {}

    private CfVkmsTester mVkmsTester;
    private String mOriginalDrmDevice;
    private boolean mSwitchedDrmDevice = false;

    @Before
    public void setUp() throws Exception {
        getDevice().enableAdbRoot();
        // Enable readback before VKMS setup so SurfaceFlinger latches READBACK_FLAG=1 during
        // vkms_controller's own restart, avoiding extra restarts across both tests.
        getDevice().executeShellV2Command("setprop " + READBACK_FLAG + " 1");
        getDevice().executeShellV2Command("settings put global sysui_demo_allowed 1");

        // Attempt configfs setup via CfVkmsTester if supported by kernel
        List<CfVkmsTester.VkmsConnectorSetup> configs = Collections.singletonList(
                CfVkmsTester.VkmsConnectorSetup.builder()
                        .setMonitor(CfVkmsTester.Monitor.REDRIX)
                        .setAdditionalOverlayPlanes(1)
                        .setEnabledAtStart(true)
                        .build());

        mVkmsTester = CfVkmsTester.createWithConfig(getDevice(), configs);
        if (mVkmsTester != null) {
            mVkmsTester.waitForDisplaysToBeOn(1, CfVkmsTester.DISPLAY_BRINGUP_TIMEOUT_MS);
            mVkmsTester.waitForUiReady(CfVkmsTester.DISPLAY_BRINGUP_TIMEOUT_MS);
        } else {
            // Kernel lacks configfs VKMS; fallback to in-tree / module VKMS device
            CommandResult wbFind =
                    getDevice().executeShellV2Command("ls -d /sys/class/drm/*-Writeback-* 2>/dev/null");
            assertTrue("No VKMS or DRM Writeback connector found on device",
                       wbFind.getStatus() == CommandStatus.SUCCESS
                               && wbFind.getStdout() != null
                               && !wbFind.getStdout().trim().isEmpty());

            mOriginalDrmDevice = getDevice().getProperty("vendor.hwc.drm.device");
            if (mOriginalDrmDevice == null || mOriginalDrmDevice.isEmpty()) {
                mOriginalDrmDevice = "/dev/dri/card0";
            }

            // Target the DRM card containing the writeback connector (typically /dev/dri/card1)
            String wbPath = wbFind.getStdout().trim().split("\\s+")[0];
            String cardName = new File(wbPath).getName().split("-")[0];
            String targetDrmDevice = "/dev/dri/" + cardName;

            if (!targetDrmDevice.equals(mOriginalDrmDevice)) {
                CLog.i("Switching HWC DRM device from %s to %s", mOriginalDrmDevice, targetDrmDevice);
                mSwitchedDrmDevice = true;
                restartDisplayStack(targetDrmDevice);
            } else {
                CfVkmsTester.waitForUiReady(getDevice(), BOOT_TIMEOUT_MS);
            }
        }
        setReadbackScreenshotEnabled(true);

        getDevice().executeShellV2Command("mkdir -p " + TMP_DIR);
    }

    @After
    public void tearDown() throws Exception {
        getDevice().executeShellV2Command(
                "am broadcast -a com.android.systemui.demo -e command exit");
        getDevice().executeShellV2Command("settings put global sysui_demo_allowed 0");
        getDevice().executeShellV2Command("setprop " + READBACK_FLAG + " 0");
        if (mVkmsTester != null) {
            mVkmsTester.close();
            mVkmsTester = null;
        } else if (mSwitchedDrmDevice && mOriginalDrmDevice != null) {
            CLog.i("Restoring original HWC DRM device: %s", mOriginalDrmDevice);
            restartDisplayStack(mOriginalDrmDevice);
            mSwitchedDrmDevice = false;
        }
        setReadbackScreenshotEnabled(false);
        // Note: TMP_DIR (/data/local/tmp/cf_writeback) is pulled into TradeFed test artifacts
        // and deleted from the device at run end by FilePullerLogCollector
        // (configured in display_config_template.xml).
    }

    /**
     * Captures a frame via DRM Writeback (hardware plane scanout via {@code --require-dpu} while
     * {@link #READBACK_FLAG} is already enabled from {@link #setUp()}) and compares it against
     * standard screencap (SurfaceFlinger RenderEngine GPU composition, forced by flipping
     * {@link #READBACK_FLAG} to {@code 0}).
     */
    @Test
    public void testWritebackVsScreenCaptureParity() throws Exception {
        final String gpuImagePath = TMP_DIR + "/writeback_gpu_screencap.png";
        final String writebackImagePath = TMP_DIR + "/writeback_dpu_screencap.png";
        final String diffImagePath = TMP_DIR + "/writeback_parity_diff.png";

        File gpuFile = null;
        File wbFile = null;
        File diffFile = null;

        try {
            // Capture Frame 1 via DRM Writeback (--require-dpu) while READBACK_FLAG=1 is active.
            setReadbackScreenshotEnabled(true);
            prepareDeterministicUiScene();
            CommandResult wbResult =
                    getDevice().executeShellV2Command("screencap --require-dpu -p " + writebackImagePath);
            assertEquals("DPU writeback screencap failed: " + wbResult.getStderr(),
                         CommandStatus.SUCCESS, wbResult.getStatus());
            assertTrue("Writeback screenshot file was not generated",
                       getDevice().doesFileExist(writebackImagePath));

            wbFile = getDevice().pullFile(writebackImagePath);
            assertNotNull("Failed to pull writeback screenshot from device", wbFile);

            BufferedImage wbImage;
            try (InputStream is = new FileInputStream(wbFile)) {
                wbImage = ImageIO.read(is);
            }
            assertNotNull("Failed to decode writeback screenshot image", wbImage);
            assertImageNotBlack(wbImage, COLOR_TOLERANCE, "VKMS Writeback (" + writebackImagePath + ")");

            // Flip READBACK_FLAG to 0 so SurfaceFlinger uses ScreenshotStrategy::Gpu for Frame 2.
            setReadbackScreenshotEnabled(false);
            prepareDeterministicUiScene();
            CommandResult gpuResult = getDevice().executeShellV2Command("screencap -p " + gpuImagePath);
            assertEquals("GPU screencap failed: " + gpuResult.getStderr(),
                         CommandStatus.SUCCESS, gpuResult.getStatus());
            assertTrue("GPU screenshot file was not generated",
                       getDevice().doesFileExist(gpuImagePath));

            gpuFile = getDevice().pullFile(gpuImagePath);
            assertNotNull("Failed to pull GPU screenshot from device", gpuFile);

            BufferedImage gpuImage;
            try (InputStream is = new FileInputStream(gpuFile)) {
                gpuImage = ImageIO.read(is);
            }
            assertNotNull("Failed to decode GPU screenshot image", gpuImage);
            assertImageNotBlack(gpuImage, COLOR_TOLERANCE, "GPU ScreenCapture (" + gpuImagePath + ")");

            // Verify dimensional consistency
            assertEquals("Image width mismatch between GPU and Writeback",
                         gpuImage.getWidth(), wbImage.getWidth());
            assertEquals("Image height mismatch between GPU and Writeback",
                         gpuImage.getHeight(), wbImage.getHeight());

            // Compute RMSE and outlier pixel ratio across frames, and generate visual diff
            BufferedImage diffImage = new BufferedImage(gpuImage.getWidth(), gpuImage.getHeight(),
                                                        BufferedImage.TYPE_INT_ARGB);
            ParityMetrics metrics = computeParityMetrics(gpuImage, wbImage, diffImage);
            diffFile = FileUtil.createTempFile("writeback_parity_diff", ".png");
            ImageIO.write(diffImage, "PNG", diffFile);
            getDevice().pushFile(diffFile, diffImagePath);
            CLog.i("Frame parity comparison: RMSE=%.2f (threshold=%.2f), outliers=%d/%d (%.4f%%, "
                   + "threshold=%.2f%%)",
                   metrics.rmse(), MAX_ALLOWABLE_RMSE,
                   metrics.outlierPixels(), metrics.totalPixels(),
                   metrics.outlierRatio() * 100.0, MAX_OUTLIER_PIXEL_RATIO * 100.0);

            assertTrue(String.format("RMSE between GPU and Writeback (%.2f) exceeds threshold (%.2f). "
                                     + "Device screenshots: gpu=%s, wb=%s, diff=%s",
                                     metrics.rmse(), MAX_ALLOWABLE_RMSE,
                                     gpuImagePath, writebackImagePath, diffImagePath),
                       metrics.rmse() <= MAX_ALLOWABLE_RMSE);
            assertTrue(String.format("Outlier pixel ratio (%.4f%%, %d/%d pixels) exceeds threshold "
                                     + "(%.2f%%). Device screenshots: gpu=%s, wb=%s, diff=%s",
                                     metrics.outlierRatio() * 100.0, metrics.outlierPixels(),
                                     metrics.totalPixels(), MAX_OUTLIER_PIXEL_RATIO * 100.0,
                                     gpuImagePath, writebackImagePath, diffImagePath),
                       metrics.outlierRatio() <= MAX_OUTLIER_PIXEL_RATIO);
        } finally {
            FileUtil.deleteFile(gpuFile);
            FileUtil.deleteFile(wbFile);
            FileUtil.deleteFile(diffFile);
        }
    }

    /**
     * Verifies that the hardware cursor plane is actively scanned out by VKMS,
     * and validates that cursor composition and DPU writeback capture succeed without errors.
     */
    @Test
    public void testCursorPlanePresenceAndScanoutIntegrity() throws Exception {
        setReadbackScreenshotEnabled(true);

        // Find the mouse evdev node. inputN and eventN numbering can differ, so read the
        // eventN child of the matching inputN instead of deriving it from the name.
        String mouseDev = "/dev/input/event4";
        CommandResult mouseFind = getDevice().executeShellV2Command(
                "for d in /sys/class/input/input*; do grep -qi mouse $d/name 2>/dev/null"
                + " && ls $d | grep -m1 '^event' && break; done");
        if (mouseFind.getStatus() == CommandStatus.SUCCESS && mouseFind.getStdout() != null
                && !mouseFind.getStdout().trim().isEmpty()) {
            mouseDev = "/dev/input/" + mouseFind.getStdout().trim();
        }

        // Baseline first so cursor frames/failures from before this test don't count.
        CursorStats before = readCursorStats();
        CursorStats after = before;
        long startTime = System.currentTimeMillis();
        while (System.currentTimeMillis() - startTime < CURSOR_POLL_TIMEOUT_MS) {
            getDevice().executeShellCommand(String.format(
                    "sendevent %s 2 0 10; sendevent %s 0 0 0; sendevent %s 2 1 10; sendevent %s 0 0 0; input keyevent WAKEUP",
                    mouseDev, mouseDev, mouseDev, mouseDev));
            RunUtil.getDefault().sleep(200);
            after = readCursorStats();
            if (after.frames() > before.frames()) {
                break;
            }
            RunUtil.getDefault().sleep(1000);
        }
        int cursorFrames = after.frames() - before.frames();
        int failedCursorFrames = after.failed() - before.failed();

        CLog.i("Cursor composition stats during test: cursorFrames=%d, failedCursorFrames=%d "
               + "(baseline %s)", cursorFrames, failedCursorFrames, before);

        // Capture and verify cursor scanout screenshot via VKMS writeback (--require-dpu)
        String cursorShotDevicePath = TMP_DIR + "/writeback_cursor_scanout.png";
        File cursorFile = null;
        try {
            CommandResult wbResult =
                    getDevice().executeShellV2Command("screencap --require-dpu -p " + cursorShotDevicePath);
            assertEquals("Cursor DPU writeback screencap failed: " + wbResult.getStderr(),
                         CommandStatus.SUCCESS, wbResult.getStatus());
            assertTrue("Cursor writeback screenshot file was not generated",
                       getDevice().doesFileExist(cursorShotDevicePath));

            cursorFile = getDevice().pullFile(cursorShotDevicePath);
            assertNotNull("Failed to pull cursor writeback screenshot from device", cursorFile);

            BufferedImage cursorImage;
            try (InputStream is = new FileInputStream(cursorFile)) {
                cursorImage = ImageIO.read(is);
            }
            assertNotNull("Failed to decode cursor writeback screenshot image", cursorImage);
            assertImageNotBlack(cursorImage, COLOR_TOLERANCE,
                                "VKMS Cursor Writeback (" + cursorShotDevicePath + ")");
        } finally {
            FileUtil.deleteFile(cursorFile);
        }

        assertEquals("Cursor plane test commits failed in HWC / VKMS atomic check. "
                     + "Device screenshot: " + cursorShotDevicePath,
                     0, failedCursorFrames);
        assertTrue("No hardware cursor plane frames detected during cursor activity. "
                   + "Device screenshot: " + cursorShotDevicePath,
                   cursorFrames > 0);
    }

    /**
     * Sets {@link #READBACK_FLAG} and restarts SurfaceFlinger if needed so FlagManager's cached
     * value matches {@code enabled}.
     */
    private void setReadbackScreenshotEnabled(boolean enabled) throws Exception {
        getDevice().executeShellV2Command("setprop " + READBACK_FLAG + (enabled ? " 1" : " 0"));
        String expectedEntry = READBACK_FLAG + ": " + enabled;
        if (!getDevice().executeShellCommand(DUMPSYS_SF).contains(expectedEntry)) {
            CLog.i("Restarting framework so SurfaceFlinger applies %s", expectedEntry);
            restartDisplayStack(null);
            assertTrue(expectedEntry + " still not active in SurfaceFlinger after restart",
                       getDevice().executeShellCommand(DUMPSYS_SF).contains(expectedEntry));
        }
    }

    /**
     * Dismisses keyguard, focuses the home screen, and freezes the SystemUI status bar via demo
     * mode so screenshots taken across a soft framework restart render a deterministic scene.
     */
    private void prepareDeterministicUiScene() throws Exception {
        getDevice().executeShellV2Command("input keyevent WAKEUP");
        getDevice().executeShellV2Command("wm dismiss-keyguard");
        getDevice().executeShellV2Command("input keyevent HOME");
        getDevice().executeShellV2Command("settings put global sysui_demo_allowed 1");
        getDevice().executeShellV2Command(
                "am broadcast -a com.android.systemui.demo -e command clock -e hhmm 1200");
        getDevice().executeShellV2Command(
                "am broadcast -a com.android.systemui.demo -e command notifications -e visible false");
        getDevice().executeShellV2Command(
                "am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false");
        RunUtil.getDefault().sleep(1000);
    }

    /** Parses drm_hwcomposer's since-boot cursor counters from dumpsys SurfaceFlinger. */
    private CursorStats readCursorStats() throws Exception {
        String out = getDevice().executeShellCommand(DUMPSYS_SF);
        Matcher block = BOOT_STATS_PATTERN.matcher(out);
        int blocks = 0;
        int frames = 0;
        int failed = 0;
        while (block.find()) {
            blocks++;
            frames += firstInt(CURSOR_FRAMES_PATTERN, block.group(1)); // 0 for "No stats yet"
            failed += firstInt(FAILED_CURSOR_FRAMES_PATTERN, block.group(1));
        }
        assertTrue("No drm_hwcomposer statistics in dumpsys SurfaceFlinger", blocks > 0);
        return new CursorStats(frames, failed);
    }

    private static int firstInt(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    /**
     * Stops the Android display/framework stack, waits for init services to reach {@code stopped}
     * before restarting (avoiding async {@code ctl.stop} -> {@code ctl.start} races), optionally
     * updates {@code vendor.hwc.drm.device}, and verifies fresh {@code surfaceflinger} and
     * {@code system_server} PIDs before waiting for UI focus.
     */
    private void restartDisplayStack(String drmDevice) throws Exception {
        String oldSfPid = getProcessPid("surfaceflinger");
        String oldSsPid = getProcessPid("system_server");

        getDevice().executeShellV2Command("stop");
        if (drmDevice != null) {
            getDevice().executeShellV2Command("stop vendor.hwcomposer-3");
            waitForServicesStopped(
                    BOOT_TIMEOUT_MS,
                    "surfaceflinger",
                    "zygote",
                    "zygote_next",
                    "vendor.hwcomposer-3");
            getDevice().executeShellV2Command("setprop vendor.hwc.drm.device " + drmDevice);
            getDevice().executeShellV2Command("start vendor.hwcomposer-3");
        } else {
            waitForServicesStopped(BOOT_TIMEOUT_MS, "surfaceflinger", "zygote", "zygote_next");
        }

        getDevice().executeShellV2Command("start");
        waitForNewProcessPids(oldSfPid, oldSsPid, BOOT_TIMEOUT_MS);
        CfVkmsTester.waitForUiReady(getDevice(), BOOT_TIMEOUT_MS);
    }

    private void waitForServicesStopped(long timeoutMs, String... services) throws Exception {
        long startTime = System.currentTimeMillis();
        while (System.currentTimeMillis() - startTime < timeoutMs) {
            boolean allStopped = true;
            for (String service : services) {
                CommandResult res = getDevice().executeShellV2Command("getprop init.svc." + service);
                String state = res.getStdout() == null ? "" : res.getStdout().trim();
                if (res.getStatus() != CommandStatus.SUCCESS
                        || (!"stopped".equals(state) && !state.isEmpty())) {
                    allStopped = false;
                    break;
                }
            }
            if (allStopped) {
                return;
            }
            RunUtil.getDefault().sleep(250);
        }
        fail("Timed out waiting for init services to stop: " + String.join(", ", services));
    }

    private void waitForNewProcessPids(String oldSfPid, String oldSsPid, long timeoutMs)
            throws Exception {
        long startTime = System.currentTimeMillis();
        while (System.currentTimeMillis() - startTime < timeoutMs) {
            String sfPid = getProcessPid("surfaceflinger");
            String ssPid = getProcessPid("system_server");
            if (!sfPid.isEmpty()
                    && !sfPid.equals(oldSfPid)
                    && !ssPid.isEmpty()
                    && !ssPid.equals(oldSsPid)) {
                return;
            }
            RunUtil.getDefault().sleep(500);
        }
        fail(String.format(
                "Timed out waiting for fresh surfaceflinger/system_server PIDs (old sf=%s, ss=%s)",
                oldSfPid, oldSsPid));
    }

    private String getProcessPid(String processName) throws Exception {
        CommandResult res = getDevice().executeShellV2Command("pidof -s " + processName);
        if (res.getStatus() == CommandStatus.SUCCESS && res.getStdout() != null) {
            return res.getStdout().trim();
        }
        return "";
    }

    /**
     * Computes the RMSE and outlier pixel ratio, and populates a high-contrast diff image for
     * visual inspection.
     */
    private ParityMetrics computeParityMetrics(
            BufferedImage imgA, BufferedImage imgB, BufferedImage diffOut) {
        int width = imgA.getWidth();
        int height = imgA.getHeight();
        long totalSquaredDiff = 0;
        long channelCount = 0;
        long outlierPixels = 0;
        long totalPixels = (long) width * height;

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int rgbA = imgA.getRGB(x, y);
                int rgbB = imgB.getRGB(x, y);

                int rDiff = Math.abs(((rgbA >> 16) & 0xFF) - ((rgbB >> 16) & 0xFF));
                int gDiff = Math.abs(((rgbA >> 8) & 0xFF) - ((rgbB >> 8) & 0xFF));
                int bDiff = Math.abs((rgbA & 0xFF) - (rgbB & 0xFF));

                totalSquaredDiff += (long) (rDiff * rDiff + gDiff * gDiff + bDiff * bDiff);
                channelCount += 3;

                if (rDiff > COLOR_TOLERANCE || gDiff > COLOR_TOLERANCE || bDiff > COLOR_TOLERANCE) {
                    outlierPixels++;
                    // Magenta highlight for discrepancy
                    diffOut.setRGB(x, y, 0xFFFF00FF);
                } else {
                    // Dark grayscale for matching background
                    int avg = (((rgbA >> 16) & 0xFF) + ((rgbA >> 8) & 0xFF) + (rgbA & 0xFF)) / 6;
                    diffOut.setRGB(x, y, (0xFF << 24) | (avg << 16) | (avg << 8) | avg);
                }
            }
        }

        double rmse = channelCount > 0 ? Math.sqrt((double) totalSquaredDiff / channelCount) : 0.0;
        double outlierRatio = totalPixels > 0 ? (double) outlierPixels / totalPixels : 0.0;
        return new ParityMetrics(rmse, outlierRatio, outlierPixels, totalPixels);
    }

    /**
     * Asserts that an image contains non-black pixels exceeding the tolerance.
     */
    private void assertImageNotBlack(BufferedImage image, int tolerance, String label) {
        int width = image.getWidth();
        int height = image.getHeight();

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int rgb = image.getRGB(x, y);
                int red = (rgb >> 16) & 0xFF;
                int green = (rgb >> 8) & 0xFF;
                int blue = rgb & 0xFF;

                if (red > tolerance || green > tolerance || blue > tolerance) {
                    return; // Successfully short-circuits on visible non-black pixel
                }
            }
        }
        fail(String.format("[%s] Image is completely black (all channels <= %d)", label, tolerance));
    }
}
