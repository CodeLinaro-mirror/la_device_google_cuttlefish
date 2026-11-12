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

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;

import com.android.tradefed.device.DeviceNotAvailableException;
import com.android.tradefed.device.ITestDevice;
import com.android.tradefed.testtype.DeviceJUnit4ClassRunner;
import com.android.tradefed.testtype.junit4.BaseHostJUnit4Test;
import com.android.tradefed.util.CommandResult;
import com.android.tradefed.util.CommandStatus;

import com.google.common.base.Splitter;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Host-driven boot verification test for Layer 0 CoreDroid ({@code aosp_cf_*_coredroid}) targets.
 *
 * <p>Validates framework-free boot completion ({@code ro.zygote=no_zygote}), absence of Java
 * framework artifacts and runtime processes, SELinux enforcing mode and {@code
 * coredroid_boot_splash} domain transition without AVC denials, and health of core native system
 * daemons including {@code keystore2}. Uses shell and property queries exclusively so it executes
 * cleanly under {@code NATIVE_DEVICE} without {@code pm} or APK installation.
 */
@RunWith(DeviceJUnit4ClassRunner.class)
public class CoredroidBootTest extends BaseHostJUnit4Test {

    private static final ImmutableSet<String> FORBIDDEN_JAVA_PROCESSES =
            ImmutableSet.of("zygote", "zygote64", "system_server", "webview_zygote");

    private static final ImmutableList<String> HEALTHY_APEXD_STATES =
            ImmutableList.of("activated", "ready");

    private static final Pattern BOOT_SPLASH_AVC_DENIAL_PATTERN =
            Pattern.compile("(?:type=1400\\b|\\bSELinux\\s*:).*\\bavc:\\s+denied\\b");

    @Test
    public void bootCompleted_withNoZygote_setsExpectedSystemProperties() throws Exception {
        ITestDevice device = getDevice();

        String sysBootCompleted = device.getProperty("sys.boot_completed");
        String devBootComplete = device.getProperty("dev.bootcomplete");
        String roZygote = device.getProperty("ro.zygote");
        String odsignKeyDone = device.getProperty("odsign.key.done");
        String odsignVerificationDone = device.getProperty("odsign.verification.done");

        assertThat(sysBootCompleted).isEqualTo("1");
        assertThat(devBootComplete).isEqualTo("1");
        assertThat(roZygote).isEqualTo("no_zygote");
        assertThat(odsignKeyDone).isEqualTo("1");
        assertThat(odsignVerificationDone).isEqualTo("1");
    }

    @Test
    public void systemPartition_excludesFrameworkAndJavaRuntimeProcesses() throws Exception {
        ITestDevice device = getDevice();

        String frameworkCheck =
                executeShellCommandChecked(
                        device,
                        "if [ ! -e /system/framework ] && [ ! -e /system/bin/app_process ]"
                                + " && [ ! -e /system/bin/app_process64 ];"
                                + " then echo ABSENT; else echo PRESENT; fi");
        String processListOutput = executeShellCommandChecked(device, "ps -A -o NAME");
        ImmutableSet<String> runningProcesses =
                ImmutableSet.copyOf(
                        Splitter.on('\n')
                                .trimResults()
                                .omitEmptyStrings()
                                .split(processListOutput));

        assertThat(frameworkCheck).isEqualTo("ABSENT");
        assertThat(runningProcesses).containsNoneIn(FORBIDDEN_JAVA_PROCESSES);
    }

    @Test
    public void selinuxAndBootSplash_enforcingWithZeroAvcDenials() throws Exception {
        ITestDevice device = getDevice();

        String enforceMode = executeShellCommandChecked(device, "getenforce");
        String splashLabel =
                executeShellCommandChecked(device, "ls -Z /system/bin/coredroid_boot_splash");
        String hasConnectedDrmDisplay =
                executeShellCommandChecked(
                        device,
                        "if grep -qx connected /sys/class/drm/card*-*/status 2>/dev/null;"
                                + " then echo CONNECTED; else echo NONE; fi");
        String splashSvcState = device.getProperty("init.svc.coredroid_boot_splash");
        String psContexts = executeShellCommandChecked(device, "ps -AZ");
        Set<String> bootSplashAvcDenials = collectBootSplashAvcDenials(device);

        assertThat(enforceMode).isEqualTo("Enforcing");
        assertThat(splashLabel).contains("u:object_r:coredroid_boot_splash_exec:s0");
        if ("CONNECTED".equals(hasConnectedDrmDisplay)) {
            assertThat(splashSvcState).isEqualTo("running");
            assertThat(psContexts).contains("u:r:coredroid_boot_splash:s0");
        }
        assertWithMessage("Unexpected SELinux AVC denials for coredroid_boot_splash")
                .that(bootSplashAvcDenials)
                .isEmpty();
    }

    @Test
    public void coreNativeDaemons_areRunningAndKeystore2IsRegistered() throws Exception {
        ITestDevice device = getDevice();

        String servicemanagerState = device.getProperty("init.svc.servicemanager");
        String voldState = device.getProperty("init.svc.vold");
        String keystore2State = device.getProperty("init.svc.keystore2");
        String apexdStatus = device.getProperty("apexd.status");
        String keystoreServiceCheck =
                executeShellCommandChecked(
                        device, "service check android.system.keystore2.IKeystoreService/default");

        assertThat(servicemanagerState).isEqualTo("running");
        assertThat(voldState).isEqualTo("running");
        assertThat(keystore2State).isEqualTo("running");
        assertThat(apexdStatus).isIn(HEALTHY_APEXD_STATES);
        assertThat(keystoreServiceCheck)
                .contains("Service android.system.keystore2.IKeystoreService/default: found");
    }

    private static String executeShellCommandChecked(ITestDevice device, String command)
            throws DeviceNotAvailableException {
        CommandResult result = device.executeShellV2Command(command);
        assertWithMessage(
                        "Shell command failed: `%s` (status=%s, exitCode=%s, stderr=%s, stdout=%s)",
                        command,
                        result.getStatus(),
                        result.getExitCode(),
                        result.getStderr(),
                        result.getStdout())
                .that(result.getStatus())
                .isEqualTo(CommandStatus.SUCCESS);
        assertWithMessage(
                        "Shell command exited non-zero: `%s` (exitCode=%s, stderr=%s, stdout=%s)",
                        command, result.getExitCode(), result.getStderr(), result.getStdout())
                .that(result.getExitCode())
                .isEqualTo(0);
        return result.getStdout() == null ? "" : result.getStdout().trim();
    }

    private static Set<String> collectBootSplashAvcDenials(ITestDevice device)
            throws DeviceNotAvailableException {
        Set<String> denials = new LinkedHashSet<>();
        String logcatOutput = executeShellCommandChecked(device, "logcat -d -b all");
        String dmesgOutput = executeShellCommandChecked(device, "dmesg");
        for (String output : ImmutableList.of(logcatOutput, dmesgOutput)) {
            for (String line : Splitter.on('\n').split(output)) {
                if (BOOT_SPLASH_AVC_DENIAL_PATTERN.matcher(line).find()
                        && (line.contains("coredroid_boot_splash")
                                || line.contains("comm=\"coredroid_boot_\""))) {
                    denials.add(line.trim());
                }
            }
        }
        return denials;
    }
}
